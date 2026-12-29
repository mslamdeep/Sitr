package main

import (
	"bytes"
	"context"
	"encoding/binary"
	"errors"
	"os"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

func sampleReply(q []byte, answers ...[]byte) []byte {
	ask, err := parseQuery(q)
	if err != nil {
		panic("bad test question")
	}
	raw := bytes.Clone(q[:ask.end])
	raw[2], raw[3] = 0x81, 0x80
	clear(raw[6:12])
	binary.BigEndian.PutUint16(raw[6:], uint16(len(answers)))
	for _, rr := range answers {
		raw = append(raw, rr...)
	}
	return raw
}

func resource(name []byte, kind byte, data ...byte) []byte {
	b := append(bytes.Clone(name), 0, kind, 0, 1, 0, 0, 0, 30, 0, byte(len(data)))
	return append(b, data...)
}

func sampleIP(addr ...byte) []byte { return resource([]byte{0xc0, 12}, 1, addr...) }
func sampleOPT(raw []byte) []byte {
	raw = bytes.Clone(raw)
	raw[11] = 1
	return append(raw, 0, 0, 41, 16, 0, 0, 0, 0, 0, 0, 6, 0, 15, 0, 2, 0, 17)
}

func TestFilterQueries(t *testing.T) {
	q := domainQuestion("Example.Org")
	parse, err := parseQuery(q)
	if err != nil || parse.name != "example.org" || parse.end != len(q) || parse.udpSize != 512 || !parse.additionalChecks() {
		t.Fatal("A")
	}
	parsed, err := parseQuery(sampleOPT(q))
	if err != nil || parsed.end != len(q) || parsed.udpSize != 1232 {
		t.Fatal("EDNS")
	}
	for _, host := range []string{"printer", "MAIL.LOCAL", "printer.lan", "foo.internal", "x.arpa", "x.home.arpa", "pc.corp", "test.localhost", "10.0.0.1"} {
		parsed, err := parseQuery(domainQuestion(host))
		if err != nil || parsed.additionalChecks() {
			t.Fatalf("extra question for private name %s", host)
		}
	}
	for _, kind := range []uint16{1, 28, 64, 65, 255, 15, 16, 33, 43} {
		binary.BigEndian.PutUint16(q[len(q)-4:], kind)
		ask, err := parseQuery(q)
		expected := kind == 1 || kind == 28 || kind == 64 || kind == 65 || kind == 255
		if err != nil || ask.additionalChecks() != expected {
			t.Fatalf("type %d", kind)
		}
	}
	for _, position := range []int{2, 3, 5, 6, 8, 10, 12, len(q) - 1} {
		b := bytes.Clone(q)
		b[position] = 255
		if _, err := parseQuery(b); err == nil {
			t.Fatalf("invalid request at %d", position)
		}
	}
	for i := 0; i < len(q); i++ {
		if _, err := parseQuery(q[:i]); err == nil {
			t.Fatal("truncated query")
		}
	}
	opt := sampleOPT(q)
	if _, err := parseQuery(opt[:len(opt)-1]); err == nil {
		t.Fatal("truncated OPT")
	}
	if _, err := parseQuery(append(q, 9)); err == nil {
		t.Fatal("trailing data")
	}
}

func TestFilterVerdicts(t *testing.T) {
	q := domainQuestion("example.org")
	ptr := []byte{192, 12}
	other := []byte{3, 'w', 'w', 'w', 192, 12}
	healthy := sampleIP(93, 184, 216, 34)
	zero := sampleIP(0, 0, 0, 0)
	nx := denied(q, len(q))
	for _, test := range []struct {
		want decision
		wire []byte
	}{
		{blocked, sampleReply(q, zero)},
		{blocked, sampleReply(q, sampleIP(94, 140, 14, 35))},
		{blocked, sampleReply(q, sampleIP(94, 140, 14, 33))},
		{safeSearch, sampleReply(q, sampleIP(216, 239, 38, 120))},
		{allowed, sampleReply(q, healthy)},
		{unknown, sampleReply(q, zero, healthy)},
		{unknown, sampleReply(q, resource(other, 1, 0, 0, 0, 0))},
		{allowed, sampleReply(q, resource(other, 1, 0, 0, 0, 0), healthy)},
		{blocked, sampleReply(q, resource(ptr, 5, other...), resource(other, 1, 0, 0, 0, 0))},
		{blocked, sampleOPT(sampleReply(q))},
		{unknown, sampleOPT(sampleReply(q, healthy))},
		{unknown, nx},
	} {
		if got, err := inspectReply(q, test.wire); err != nil || got != test.want {
			t.Fatalf("got %v want %v (%v)", got, test.want, err)
		}
	}
	mismatch := domainQuestion("example.net")
	raw := sampleReply(q, zero)
	if _, err := inspectReply(mismatch, raw); err == nil {
		t.Fatal("mismatched owner")
	}
	for _, i := range []int{0, 2, 3, 5, len(q) - 1, len(q) + 1, len(raw) - 5} {
		b := bytes.Clone(raw)
		b[i] = 255
		if _, err := inspectReply(q, b); err == nil {
			t.Fatalf("invalid reply at %d", i)
		}
	}
	for i := 0; i < len(raw); i++ {
		if _, err := inspectReply(q, raw[:i]); err == nil {
			t.Fatal("truncated answer")
		}
	}
	for _, invalid := range [][]byte{
		sampleReply(q, resource(ptr, 5, ptr...)),
		sampleReply(q, resource(ptr, 1, 0, 0)),
		sampleReply(q, resource([]byte{192, 13}, 1, 0, 0, 0, 0)),
		append(raw, 0),
	} {
		if _, err := inspectReply(q, invalid); err == nil {
			t.Fatal("malformed answer")
		}
	}
}

func fixed(v decision) exchange {
	return func(_ context.Context, q []byte) ([]byte, decision, error) {
		return sampleReply(q), v, nil
	}
}

func fakeFilter(p, a, b exchange) *familyFilter {
	return &familyFilter{primary: p, extra: [2]supplemental{{ask: a}, {ask: b}}}
}

func TestDedicatedHostsStayLocal(t *testing.T) {
	for _, line := range strings.Split(suggestiveHosts, "\n") {
		fields := strings.Fields(line)
		if len(fields) == 0 || strings.HasPrefix(fields[0], "#") {
			continue
		}
		if len(fields) != 2 || (fields[0] != "block" && fields[0] != "context") {
			t.Fatalf("invalid source rule %q", line)
		}
		for _, name := range []string{fields[1], "cdn." + fields[1]} {
			q, err := parseQuery(domainQuestion(name))
			if err != nil || q.blockedLocally() != (fields[0] == "block") {
				t.Fatalf("unexpected local DNS policy for %s (%s)", name, fields[0])
			}
		}
	}
	noNetwork := func(context.Context, []byte) ([]byte, decision, error) {
		t.Error("locally blocked question reached a provider")
		return nil, unknown, errDNS
	}
	filter := fakeFilter(noNetwork, noNetwork, noNetwork)
	for _, host := range []string{
		"microbikini.co", "x.CDN.MicroBikini.CO", "_https._tcp.microbikini.co",
		"NUDITY.example", "cdn.my-Nude-Pics.example", "_https._tcp.nakedphotos.example",
		"NUDE.example", "media.naked.example", "photos.Sexy.example",
		"sexy-hot-girls.example", "new.porn-tube.example", "p.o.r.n.example",
		"pornvideos.example", "www.xn--kgbecv9l.example", "xn--wgbp6c.example",
	} {
		for _, kind := range []uint16{1, 28, 64, 65, 255, 16} {
			q := domainQuestion(host)
			q[0], q[1], q[3] = 0x98, 0x76, 0x10
			binary.BigEndian.PutUint16(q[len(q)-4:], kind)
			got, err := filter.resolve(context.Background(), sampleOPT(q))
			if err != nil || !bytes.Equal(got, denied(q, len(q))) {
				t.Fatalf("expected local NXDOMAIN for %s type %d, got %x %v", host, kind, got, err)
			}
		}
	}
	pass := fakeFilter(fixed(allowed), fixed(allowed), fixed(allowed))
	for _, host := range []string{
		"unsplash.com", "images.unsplash.com", "notmicrobikini.co", "microbikini.co.example.org",
		"www.magnific.com", "hot.example", "sex.example", "essex.example", "compornament.example",
		"nude-lipstick.example", "the-naked-eye.example", "sexy-brand.example", "www.porn-recovery.org", "anti-porn.example",
		"porn.school.edu", "nudity.nhs.uk", "nudity.testcategory.com", "nudity.lan", "nudes.local",
		"porn.internal", "porn.test", "porn.invalid", "_porn._tcp.example.org",
	} {
		q := domainQuestion(host)
		got, err := pass.resolve(context.Background(), q)
		if err != nil || !bytes.Equal(got, sampleReply(q)) {
			t.Fatalf("expected normal resolution for %s, got %x %v", host, got, err)
		}
	}
}

func TestFilterPolicy(t *testing.T) {
	q := domainQuestion("WWW.Google.COM")
	q[0], q[1], q[len(q)-3] = 0x16, 0x42, 28
	q = sampleOPT(q)
	primary := sampleReply(q, resource([]byte{192, 12}, 28, 32, 1, 72, 96, 72, 2, 0, 50, 0, 0, 0, 0, 0, 0, 0, 120))
	pass := func(_ context.Context, packet []byte) ([]byte, decision, error) {
		if !bytes.Equal(q, packet) {
			t.Error("modified primary question")
		}
		return primary, safeSearch, nil
	}
	veto := func(_ context.Context, packet []byte) ([]byte, decision, error) {
		if !bytes.Equal(domainQuestion("www.google.com"), packet) {
			t.Error("secondary leaked ID, EDNS or type")
		}
		return sampleReply(packet), blocked, nil
	}
	unavailable := func(context.Context, []byte) ([]byte, decision, error) { return nil, unknown, context.DeadlineExceeded }
	for _, test := range []struct {
		a, b exchange
		deny bool
	}{
		{veto, fixed(allowed), true}, {fixed(allowed), veto, true}, {unavailable, veto, true},
		{fixed(allowed), fixed(allowed), false}, {unavailable, unavailable, false},
	} {
		f := fakeFilter(pass, test.a, test.b)
		raw, err := f.resolve(context.Background(), q)
		if err != nil {
			t.Fatal(err)
		}
		if test.deny {
			if !bytes.Equal(raw, denied(q, len(q)-17)) {
				t.Fatal("wrong NXDOMAIN or leaked EDNS")
			}
		} else if !bytes.Equal(raw, primary) {
			t.Fatal("replaced SafeSearch mapping")
		}
	}
	if _, err := fakeFilter(unavailable, fixed(allowed), fixed(allowed)).resolve(context.Background(), q); err == nil {
		t.Fatal("missing primary")
	}
	if _, err := fakeFilter(pass, veto, veto).resolve(context.Background(), q[:5]); err == nil {
		t.Fatal("accepted short input")
	}
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	if _, err := fakeFilter(pass, veto, veto).resolve(ctx, q); !errors.Is(err, context.Canceled) {
		t.Fatal("cancelled context")
	}
}

func TestFilterCachesKnownDecisionsOnly(t *testing.T) {
	var count atomic.Int32
	s := supplemental{ask: func(context.Context, []byte) ([]byte, decision, error) {
		count.Add(1)
		return nil, allowed, nil
	}}
	var workers sync.WaitGroup
	q := domainQuestion("example.org")
	for range 20 {
		workers.Add(1)
		go func() {
			defer workers.Done()
			if s.lookup(context.Background(), q) != allowed {
				t.Error("missing decision")
			}
		}()
	}
	workers.Wait()
	if count.Load() != 1 {
		t.Fatalf("duplicate requests %d", count.Load())
	}
	s.ask = fixed(unknown)
	for range 2 {
		s.lookup(context.Background(), domainQuestion("example.net"))
	}
	if len(s.cache) != 1 {
		t.Fatal("cached unknown")
	}
	s.ask = fixed(blocked)
	for n := range 500 {
		s.lookup(context.Background(), domainQuestion(strconv.Itoa(n)+".example.org"))
	}
	if len(s.cache) > 384 {
		t.Fatal("unbounded cache")
	}
}

func TestProbeNeedsAllThreeAndSafeControls(t *testing.T) {
	verified := func(_ context.Context, q []byte) ([]byte, decision, error) {
		name, _ := parseQuery(q)
		switch name.name {
		case "badexample.com":
			return denied(q, len(q)), unknown, nil
		case "nudity.testcategory.com":
			return sampleReply(q), blocked, nil
		case "www.google.com":
			return sampleReply(q), safeSearch, nil
		default:
			return sampleReply(q), allowed, nil
		}
	}
	if !fakeFilter(verified, verified, fixed(allowed)).probe(context.Background()) {
		t.Fatal("valid checks")
	}
	if fakeFilter(verified, fixed(allowed), fixed(allowed)).probe(context.Background()) {
		t.Fatal("ordinary DNS at family endpoint")
	}
	if fakeFilter(fixed(allowed), fixed(allowed), fixed(allowed)).probe(context.Background()) {
		t.Fatal("false pass")
	}
	if fakeFilter(verified, verified, fixed(unknown)).probe(context.Background()) {
		t.Fatal("missing supplemental")
	}
}

func TestFilterLive(t *testing.T) {
	if os.Getenv("SITR_LIVE_DOH") != "1" {
		t.Skip("optional family DNS reachability")
	}
	ctx, cancel := context.WithTimeout(context.Background(), 12*time.Second)
	defer cancel()
	if !probe(ctx) {
		for _, test := range []struct {
			ask  exchange
			name string
		}{
			{families.primary, "example.org"}, {families.extra[0].ask, "example.org"}, {families.extra[1].ask, "example.org"},
			{families.primary, "www.google.com"}, {families.primary, "badexample.com"},
			{families.extra[0].ask, "nudity.testcategory.com"},
		} {
			wire, v, err := test.ask(ctx, domainQuestion(test.name))
			if err != nil {
				t.Logf("fixed control %s: %v", test.name, err)
			} else {
				t.Logf("fixed control %s rcode %d verdict %d", test.name, wire[3]&15, v)
			}
		}
		t.Fatal("family verification failed")
	}
	q := domainQuestion("www.google.com")
	q[0], q[1] = 12, 34
	reply, err := resolve(ctx, q)
	if err != nil {
		t.Fatal(err)
	}
	if v, err := inspectReply(q, reply); err != nil || v != safeSearch {
		t.Fatalf("primary mapping lost %v %v", v, err)
	}
}
