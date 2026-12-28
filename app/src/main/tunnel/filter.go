package main

import (
	"encoding/binary"
	"net/netip"
	"strings"
)

// Only dedicated public resolvers, not entire cloud networks. This does not
// recognize arbitrary HTTPS proxies and inspects no TLS or HTTP payload.
var resolverIPs = func() map[netip.Addr]bool {
	set := make(map[netip.Addr]bool)
	for _, s := range strings.Fields(
		"8.8.8.8 8.8.4.4 2001:4860:4860::8888 2001:4860:4860::8844 " +
			"1.1.1.1 1.0.0.1 1.1.1.2 1.0.0.2 1.1.1.3 1.0.0.3 2606:4700:4700::1111 2606:4700:4700::1001 " +
			"9.9.9.9 149.112.112.112 2620:fe::fe 2620:fe::9 94.140.14.14 94.140.15.15 " +
			"208.67.222.222 208.67.220.220 45.90.28.0 45.90.30.0 76.76.2.0 76.76.19.0") {
		set[netip.MustParseAddr(s)] = true
	}
	return set
}()
var protectedNames = strings.Fields("dns.google dns.google.com cloudflare-dns.com one.one.one.one dns.quad9.net dns.adguard.com dns.adguard-dns.com dns.nextdns.io doh.opendns.com doh.familyshield.opendns.com dns0.eu dns.sb dns.mullvad.net doh.cleanbrowsing.org dns.controld.com dns.alidns.com doh.pub dnscrypt.info doh.dnscrypt.info dns.switch.ch dns.twnic.tw dnsforge.de use-application-dns.net")
var nat64 = netip.MustParsePrefix("64:ff9b::/96")

func blocked(dst netip.AddrPort) bool {
	ip := dst.Addr().Unmap()
	if nat64.Contains(ip) {
		b := ip.As16()
		ip = netip.AddrFrom4([4]byte(b[12:]))
	}
	if !ip.IsValid() || ip.IsUnspecified() || ip.IsLoopback() || ip.IsMulticast() || ip.IsLinkLocalUnicast() || dst.Port() == 0 {
		return true
	}
	switch dst.Port() {
	case 53:
		return false // Both UDP and TCP are redirected to the family resolver.
	case 853, 784, 8853:
		return true
	}
	return resolverIPs[ip] || ip.String() == "192.0.2.53" || ip.String() == "2001:db8:5349::53"
}

func question(q []byte) (string, int) {
	if len(q) < 17 || len(q) > 8192 || q[2]&0xfa != 0 || binary.BigEndian.Uint16(q[4:]) != 1 ||
		binary.BigEndian.Uint32(q[6:10]) != 0 {
		return "", 0
	}
	var name strings.Builder
	for i := 12; i < len(q) && i < 267; {
		size := int(q[i])
		i++
		if size == 0 {
			if i+4 > len(q) || binary.BigEndian.Uint16(q[i+2:]) != 1 {
				return "", 0
			}
			return strings.ToLower(name.String()), i + 4
		}
		if size > 63 || i+size > len(q) {
			return "", 0
		}
		if name.Len() != 0 {
			name.WriteByte('.')
		}
		name.Write(q[i : i+size])
		i += size
	}
	return "", 0
}
func shortReply(q []byte, code byte, truncated bool) []byte {
	_, end := question(q)
	if end == 0 {
		return nil
	}
	reply := append([]byte(nil), q[:end]...)
	reply[2] = 0x80 | (q[2] & 1)
	if truncated {
		reply[2] |= 2
	}
	reply[3] = 0x80 | (q[3] & 16) | code
	clear(reply[6:12])
	return reply
}
func filter(q []byte, resolve func([]byte) []byte) []byte {
	host, end := question(q)
	if end == 0 {
		return nil
	}
	for _, name := range protectedNames {
		if host == name || strings.HasSuffix(host, "."+name) {
			return shortReply(q, 3, false)
		}
	}
	answer := resolve(q)
	if len(answer) < 12 || len(answer) > 65535 || answer[0] != q[0] || answer[1] != q[1] || answer[2]&0x80 == 0 {
		return shortReply(q, 2, false)
	}
	return answer
}
