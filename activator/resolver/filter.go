package main

import (
	"bytes"
	"context"
	"crypto/sha256"
	"crypto/tls"
	_ "embed"
	"encoding/binary"
	"errors"
	"io"
	"mime"
	"net"
	"net/http"
	"net/netip"
	"regexp"
	"strings"
	"sync"
	"time"
)

var errDNS = errors.New("invalid DNS exchange")

//go:embed lists/vision/suggestive.hosts
var suggestiveHosts string

// Mixed sources require page context and must stay out of DNS blocking.
var dedicatedHosts = func() map[string]bool {
	hosts := make(map[string]bool)
	for _, line := range strings.Split(suggestiveHosts, "\n") {
		fields := strings.Fields(line)
		if len(fields) == 2 && fields[0] == "block" && strings.Contains(fields[1], ".") {
			hosts[strings.ToLower(fields[1])] = true
		}
	}
	return hosts
}()

// Match complete DNS tokens, not arbitrary substrings. Keep these in sync with
// Android MultiDns. Ambiguous words like "hot" need an explicit media context.
var explicitName = regexp.MustCompile("(^|[.])(nude|naked|sexy)[.]|(^|[.-])(" +
	"p[.-]?o[.-]?r[.-]?n(o|ography|hub|tube|stars?|videos?|pics|hd)?|free-?porn|nudity|nudes|" +
	"(nude|naked|erotic|xxx|sex|sexy|sexy-?hot|hot)-?(girls?|women|models?|photos?|pics|videos?|images?|gallery)|" +
	// Whole IDNA labels for Arabic, Hebrew and Russian.
	"xn--(wgbp6c|kgbecv9l|mgbacv9l|kgbecft8o|mgbacft8o|ngbs7dgc?|mgbaj0a2b0g|mgbew5a|ygba1c|9dba6aov|m1abbbg)" +
	")([.-]|$)")

var supportName = regexp.MustCompile("(^|[.])(anti-?porn|quit-?porn|no-?porn|porn-?(addiction|help|recovery|therapy|treatment|free|blocker))[.][a-z]{2,}$")

// wireReader.name has already folded ASCII case and checked label boundaries.
func (q dnsQuestion) blockedLocally() bool {
	for name := q.name; name != ""; {
		if dedicatedHosts[name] {
			return true
		}
		_, name, _ = strings.Cut(name, ".")
	}
	host := q.name
	if i := strings.LastIndexByte(host, '_'); i >= 0 {
		_, host, _ = strings.Cut(host[i:], ".")
	}
	// Leave the synthetic provider probe to the actual providers. A local
	// denial would conceal a failed upstream test.
	if !publicName(host) || host == "nudity.testcategory.com" ||
		strings.HasSuffix(host, ".edu") || strings.HasSuffix(host, ".gov") ||
		strings.HasSuffix(host, ".ac.uk") || strings.HasSuffix(host, ".nhs.uk") {
		return false
	}
	return explicitName.MatchString(host) && !supportName.MatchString(host)
}

const (
	maxDNSWire      = 65535
	secondaryBudget = 1850 * time.Millisecond
)

type dnsQuestion struct {
	name         string
	qtype        uint16
	end, udpSize int
}

type wireReader struct {
	msg    []byte
	pos    int
	labels map[int]bool
}

// A pointer may target only a label already parsed in an earlier name.
func (r *wireReader) name() (string, bool) {
	var out strings.Builder
	start, p, resume, jumps := r.pos, r.pos, -1, 0
	for p < len(r.msg) {
		r.labels[p] = true
		n := int(r.msg[p])
		p++
		if n == 0 {
			if resume != -1 {
				p = resume
			}
			r.pos = p
			return out.String(), true
		}
		if n&0xc0 == 0xc0 && p < len(r.msg) {
			target := (n&63)<<8 | int(r.msg[p])
			jumps++
			if target >= start || !r.labels[target] || jumps > 16 {
				return "", false
			}
			if resume == -1 {
				resume = p + 1
			}
			p = target
			continue
		}
		if n > 63 || p+n > len(r.msg) {
			return "", false
		}
		if out.Len() > 0 {
			out.WriteByte('.')
		}
		if out.Len()+n > 253 {
			return "", false
		}
		for _, c := range r.msg[p : p+n] {
			if c == '.' || c == 0 {
				return "", false
			}
			if c >= 'A' && c <= 'Z' {
				c += 'a' - 'A'
			}
			out.WriteByte(c)
		}
		p += n
	}
	return "", false
}

func word(b []byte) uint16 { return binary.BigEndian.Uint16(b) }

func (r *wireReader) question() (dnsQuestion, error) {
	name, ok := r.name()
	if !ok || r.pos+4 > len(r.msg) || word(r.msg[r.pos+2:]) != 1 || word(r.msg[r.pos:]) == 0 {
		return dnsQuestion{}, errDNS
	}
	r.pos += 4
	return dnsQuestion{name, word(r.msg[r.pos-4:]), r.pos, 512}, nil
}

// RFC 8914: blocked, censored or filtered. Client prohibition is not a content verdict.
func ednsVerdict(data []byte) (bool, error) {
	denied := false
	for len(data) != 0 {
		if len(data) < 4 {
			return false, errDNS
		}
		code, n := word(data), int(word(data[2:]))
		data = data[4:]
		if n > len(data) {
			return false, errDNS
		}
		if code == 15 {
			if n < 2 {
				return false, errDNS
			}
			if info := word(data); info >= 15 && info <= 17 {
				denied = true
			}
		}
		data = data[n:]
	}
	return denied, nil
}

func parseQuery(raw []byte) (dnsQuestion, error) {
	if len(raw) < 17 || len(raw) > maxDNSWire || raw[2]&0xfe != 0 || raw[3]&0xcf != 0 ||
		word(raw[4:]) != 1 || word(raw[6:]) != 0 || word(raw[8:]) != 0 || word(raw[10:]) > 1 {
		return dnsQuestion{}, errDNS
	}
	r := wireReader{raw, 12, make(map[int]bool)}
	q, err := r.question()
	if err != nil {
		return dnsQuestion{}, err
	}
	extra := raw[q.end:]
	if word(raw[10:]) == 0 {
		if len(extra) != 0 {
			return dnsQuestion{}, errDNS
		}
		return q, nil
	}
	if len(extra) < 11 || extra[0] != 0 || word(extra[1:]) != 41 || word(extra[5:]) != 0 ||
		int(word(extra[9:])) != len(extra)-11 {
		return dnsQuestion{}, errDNS
	}
	if _, err := ednsVerdict(extra[11:]); err != nil {
		return dnsQuestion{}, err
	}
	q.udpSize = min(1232, max(512, int(word(extra[3:]))))
	return q, nil
}

func (q dnsQuestion) additionalChecks() bool {
	switch q.qtype {
	case 1, 28, 64, 65, 255:
	default:
		return false
	}
	return publicName(q.name)
}

func publicName(name string) bool {
	if !strings.Contains(name, ".") {
		return false
	}
	for _, suffix := range []string{".local", ".localhost", ".arpa", ".lan", ".internal", ".home", ".localdomain", ".corp", ".intranet", ".private", ".test", ".invalid", ".onion"} {
		if strings.HasSuffix(name, suffix) {
			return false
		}
	}
	for _, c := range name {
		if !(c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '_' || c == '-' || c == '.') {
			return false
		}
	}
	if ip, err := netip.ParseAddr(name); err == nil && (!ip.IsGlobalUnicast() || ip.IsPrivate()) {
		return false
	}
	return true
}

// Names here are already validated by the wire parser or are fixed probe names.
func domainQuestion(name string) []byte {
	out := make([]byte, 12, 18+len(name))
	out[2], out[5] = 1, 1
	for _, label := range strings.Split(name, ".") {
		out = append(out, byte(len(label)))
		out = append(out, label...)
	}
	return append(out, 0, 0, 1, 0, 1)
}

func denied(original []byte, end int) []byte {
	msg := bytes.Clone(original[:end])
	msg[2], msg[3] = 0x80|original[2]&1, 0x83|original[3]&16
	clear(msg[6:12])
	return msg
}

type decision uint8

const (
	unknown decision = iota
	allowed
	blocked
	safeSearch
	moderate
	mixed
)

func addressVerdict(raw []byte) decision {
	ip, ok := netip.AddrFromSlice(raw)
	if !ok {
		return unknown
	}
	if ip.IsUnspecified() || ip == netip.MustParseAddr("94.140.14.35") || ip == netip.MustParseAddr("94.140.14.33") {
		return blocked
	}
	if ip == netip.MustParseAddr("216.239.38.120") || ip == netip.MustParseAddr("2001:4860:4802:32::78") {
		return safeSearch
	}
	if ip == netip.MustParseAddr("216.239.38.119") || ip == netip.MustParseAddr("2001:4860:4802:32::77") {
		return moderate
	}
	if ip.IsPrivate() || !ip.IsGlobalUnicast() {
		return unknown
	}
	return allowed
}

// Only the requested owner and its CNAME chain can supply a verdict. Authority
// and additional records must be well formed, but cannot veto an unrelated name.
func inspectReply(query, msg []byte) (decision, error) {
	if len(msg) < 17 || len(msg) > maxDNSWire || len(query) < 17 || word(msg) != word(query) ||
		msg[2]&0xfa != 0x80 || msg[3]&0x40 != 0 || word(msg[4:]) != 1 {
		return unknown, errDNS
	}
	qr := wireReader{query, 12, make(map[int]bool)}
	wanted, err := qr.question()
	if err != nil {
		return unknown, err
	}
	r := wireReader{msg, 12, make(map[int]bool)}
	question, err := r.question()
	if err != nil || question != wanted {
		return unknown, errDNS
	}
	answers, authority, extra := int(word(msg[6:])), int(word(msg[8:])), int(word(msg[10:]))
	total := answers + authority + extra
	rcode := msg[3] & 15
	if total > 256 || (rcode == 5 && answers > 0) {
		return unknown, errDNS
	}
	aliases := make(map[string]string)
	addresses := make(map[string]decision)
	opt, deny := false, false
	for i := 0; i < total; i++ {
		start := r.pos
		owner, ok := r.name()
		if !ok || r.pos+10 > len(msg) {
			return unknown, errDNS
		}
		header := msg[r.pos : r.pos+10]
		kind, class := word(header), word(header[2:])
		r.pos += 10
		end := r.pos + int(word(header[8:]))
		if end > len(msg) {
			return unknown, errDNS
		}
		data := msg[r.pos:end]
		switch {
		case kind == 41:
			if opt || i < answers+authority || msg[start] != 0 || word(header[4:]) != 0 {
				return unknown, errDNS
			}
			opt = true
			deny, err = ednsVerdict(data)
			if err != nil {
				return unknown, err
			}
		case class != 1 || kind == 1 && len(data) != 4 || kind == 28 && len(data) != 16:
			return unknown, errDNS
		case kind == 5:
			target, ok := r.name()
			if !ok || r.pos != end {
				return unknown, errDNS
			}
			if i < answers {
				if _, dup := aliases[owner]; dup {
					return unknown, errDNS
				}
				aliases[owner] = target
			}
		case i < answers && kind == question.qtype && (kind == 1 || kind == 28):
			value := addressVerdict(data)
			if earlier, seen := addresses[owner]; seen && earlier != value {
				value = mixed
			}
			addresses[owner] = value
		}
		r.pos = end
	}
	if r.pos != len(msg) {
		return unknown, errDNS
	}
	if rcode != 0 && rcode != 5 {
		return unknown, nil
	}
	owner := question.name
	for n := 0; ; n++ {
		alias, ok := aliases[owner]
		if !ok {
			break
		}
		if _, ok := addresses[owner]; ok || n >= 12 {
			return unknown, errDNS
		}
		owner = alias
	}
	value, found := addresses[owner]
	if deny && !found {
		return blocked, nil
	}
	if value == mixed || deny && value != blocked {
		return unknown, nil
	}
	return value, nil
}

type exchange func(context.Context, []byte) ([]byte, decision, error)

// The OS may point to our own listener. Bootstrap only from these numeric
// addresses and let TLS verify the public hostname, including during failover.
func newDoH(host, path string, ips ...string) exchange {
	transport := &http.Transport{
		DialContext: func(ctx context.Context, network, addr string) (net.Conn, error) {
			if addr != net.JoinHostPort(host, "443") {
				return nil, errDNS
			}
			d := net.Dialer{Timeout: 650 * time.Millisecond, KeepAlive: 30 * time.Second}
			for _, ip := range ips {
				if ctx.Err() != nil {
					break
				}
				if _, err := netip.ParseAddr(ip); err != nil {
					return nil, errDNS
				}
				conn, err := d.DialContext(ctx, "tcp", net.JoinHostPort(ip, "443"))
				if err == nil {
					return conn, nil
				}
			}
			return nil, errUnreachable
		},
		TLSClientConfig:   &tls.Config{ServerName: host, MinVersion: tls.VersionTLS12},
		ForceAttemptHTTP2: true, DisableCompression: true,
		MaxConnsPerHost: 16, MaxIdleConnsPerHost: 8, IdleConnTimeout: 45 * time.Second,
		TLSHandshakeTimeout: 1800 * time.Millisecond, MaxResponseHeaderBytes: 16384,
	}
	client := &http.Client{
		Transport: transport, Timeout: 4200 * time.Millisecond,
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
	}
	url := "https://" + host + path
	return func(ctx context.Context, query []byte) ([]byte, decision, error) {
		packet := bytes.Clone(query)
		packet[0], packet[1] = 0, 0
		req, err := http.NewRequestWithContext(ctx, http.MethodPost, url, bytes.NewReader(packet))
		if err != nil {
			return nil, unknown, err
		}
		req.Header.Set("Accept", "application/dns-message")
		req.Header.Set("Content-Type", "application/dns-message")
		resp, err := client.Do(req)
		if err != nil {
			return nil, unknown, err
		}
		defer resp.Body.Close()
		switch resp.StatusCode {
		case http.StatusBadGateway, http.StatusServiceUnavailable, http.StatusGatewayTimeout:
			return nil, unknown, errUnreachable
		}
		media, _, err := mime.ParseMediaType(resp.Header.Get("Content-Type"))
		if resp.StatusCode != 200 || err != nil || media != "application/dns-message" || resp.ContentLength > maxDNSWire {
			return nil, unknown, errDNS
		}
		msg, err := io.ReadAll(io.LimitReader(resp.Body, maxDNSWire+1))
		if err != nil {
			return nil, unknown, err
		}
		value, err := inspectReply(packet, msg)
		if err != nil {
			return nil, unknown, err
		}
		msg[0], msg[1] = query[0], query[1]
		return msg, value, nil
	}
}

type checkedName struct {
	done    chan struct{}
	expires time.Time
	value   decision
}

type supplemental struct {
	ask   exchange
	mu    sync.Mutex
	cache map[[sha256.Size]byte]*checkedName
}

// Share simultaneous A/AAAA/HTTPS requests. Only hashed names and short-lived
// decisions are retained. A failed lookup is never cached as a grant or a veto.
func (s *supplemental) lookup(ctx context.Context, q []byte) decision {
	key := sha256.Sum256(q)
	s.mu.Lock()
	if s.cache == nil {
		s.cache = make(map[[sha256.Size]byte]*checkedName)
	}
	if hit := s.cache[key]; hit != nil && time.Now().Before(hit.expires) {
		s.mu.Unlock()
		select {
		case <-hit.done:
			return hit.value
		case <-ctx.Done():
			return unknown
		}
	}
	if len(s.cache) >= 384 {
		for hash := range s.cache {
			delete(s.cache, hash)
			break
		}
	}
	next := &checkedName{done: make(chan struct{}), expires: time.Now().Add(30 * time.Second)}
	s.cache[key] = next
	s.mu.Unlock()
	_, v, err := s.ask(ctx, q)
	if err != nil || ctx.Err() != nil {
		v = unknown
	}
	s.mu.Lock()
	if v == unknown && s.cache[key] == next {
		delete(s.cache, key)
	}
	next.value = v
	close(next.done)
	s.mu.Unlock()
	return v
}

type familyFilter struct {
	primary exchange
	extra   [2]supplemental
	standby *familyStandby
}

var families = familyFilter{
	standby: &familyStandby{},
	primary: newDoH("doh.cleanbrowsing.org", "/doh/family-filter/",
		"185.228.168.168", "2a0d:2a00:1::", "185.228.169.168", "2a0d:2a00:2::"),
	extra: [2]supplemental{
		{ask: newDoH("family.cloudflare-dns.com", "/dns-query",
			"1.1.1.3", "2606:4700:4700::1113", "1.0.0.3", "2606:4700:4700::1003")},
		{ask: newDoH("family.adguard-dns.com", "/dns-query",
			"94.140.14.15", "2a10:50c0::bad1:ff", "94.140.15.16", "2a10:50c0::bad2:ff")},
	},
}

func resolve(ctx context.Context, query []byte) ([]byte, error) {
	return families.resolve(ctx, query)
}

func (f *familyFilter) resolve(ctx context.Context, query []byte) ([]byte, error) {
	q, err := parseQuery(query)
	if err != nil {
		return nil, err
	}
	if ctx.Err() != nil {
		return nil, ctx.Err()
	}
	if q.blockedLocally() {
		return denied(query, q.end), nil
	}
	var votes chan decision
	if q.additionalChecks() {
		check, cancel := context.WithTimeout(ctx, secondaryBudget)
		defer cancel()
		short := domainQuestion(q.name)
		votes = make(chan decision, len(f.extra))
		for i := range f.extra {
			provider := &f.extra[i]
			go func() { votes <- provider.lookup(check, short) }()
		}
	}
	raw, v, err := f.upstream(ctx, q, query)
	if err != nil {
		return nil, err
	}
	if ctx.Err() != nil {
		return nil, ctx.Err()
	}
	if len(raw) < 12 {
		return nil, errDNS
	}
	if raw[3]&15 == 3 {
		return raw, nil
	}
	if v == blocked {
		return denied(query, q.end), nil
	}
	for i := 0; i < cap(votes); i++ {
		select {
		case result := <-votes:
			if result == blocked {
				return denied(query, q.end), nil
			}
		case <-ctx.Done():
			return nil, ctx.Err()
		}
	}
	return raw, nil
}

// Explicit health checks always contact all three directly, even during failover.
func probe(ctx context.Context) bool {
	return families.probe(ctx)
}

func (f *familyFilter) probe(ctx context.Context) bool {
	tests := []struct {
		ask  exchange
		host string
		want decision
	}{
		{f.primary, "example.org", allowed},
		{f.extra[0].ask, "example.org", allowed},
		{f.extra[0].ask, "nudity.testcategory.com", blocked},
		{f.extra[1].ask, "example.org", allowed},
		{f.primary, "www.google.com", safeSearch},
		{f.primary, "badexample.com", blocked},
	}
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	passed := make(chan bool, len(tests))
	for _, t := range tests {
		test := t
		go func() {
			raw, v, err := test.ask(ctx, domainQuestion(test.host))
			ok := err == nil && len(raw) >= 12
			if ok && test.want == blocked {
				ok = (test.host == "badexample.com" && raw[3]&15 == 3 && word(raw[6:]) == 0) || v == blocked
			} else if ok {
				ok = raw[3]&15 == 0 && v == test.want
			}
			passed <- ok
		}()
	}
	for range tests {
		select {
		case ok := <-passed:
			if !ok {
				return false
			}
		case <-ctx.Done():
			return false
		}
	}
	return ctx.Err() == nil
}
