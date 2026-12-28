package main

import (
	"bytes"
	"encoding/binary"
	"net/netip"
	"strings"
	"testing"
)

// All domain names and IPs used here are test data; the resolver is in memory.
func testQuery(host string, typ uint16) []byte {
	wire := []byte{0x53, 0x49, 0x01, 0x00, 0, 1, 0, 0, 0, 0, 0, 0}
	if host != "" {
		for _, label := range strings.Split(host, ".") {
			wire = append(wire, byte(len(label)))
			wire = append(wire, label...)
		}
	}
	wire = append(wire, 0)
	wire = binary.BigEndian.AppendUint16(wire, typ)
	return binary.BigEndian.AppendUint16(wire, 1)
}

func testAnswer(q []byte) []byte {
	out := bytes.Clone(q)
	out[2] |= 0x80
	out[3] |= 0x80
	return out
}

func TestResolverPortsAndAddresses(t *testing.T) {
	for _, ip := range []string{"192.0.2.7", "2001:db8:1::8", "192.168.0.4", "fd20:57::1"} {
		for _, port := range []uint16{853, 784, 8853} {
			addr := netip.AddrPortFrom(netip.MustParseAddr(ip), port)
			if !blocked(addr) {
				t.Errorf("encrypted DNS port permitted on %s", addr)
			}
		}
		for _, port := range []uint16{53, 80, 443, 8080} {
			addr := netip.AddrPortFrom(netip.MustParseAddr(ip), port)
			if blocked(addr) {
				t.Errorf("ordinary traffic or intercepted port 53 denied on %s", addr)
			}
		}
	}
	for _, ip := range []string{
		"8.8.8.8", "8.8.4.4", "1.1.1.1", "9.9.9.9", "94.140.14.14", "208.67.222.222",
		"45.90.28.0", "76.76.2.0", "2001:4860:4860::8888", "2606:4700:4700::1111",
		"2620:fe::fe", "::ffff:8.8.8.8", "64:ff9b::808:808", "64:ff9b::101:101",
		"192.0.2.53", "2001:db8:5349::53",
	} {
		addr := netip.MustParseAddr(ip)
		if blocked(netip.AddrPortFrom(addr, 53)) {
			t.Errorf("DNS for %s should reach local interception", addr)
		}
		for _, port := range []uint16{80, 443, 853, 8443} {
			if !blocked(netip.AddrPortFrom(addr, port)) {
				t.Errorf("dedicated resolver %s permitted on port %d", addr, port)
			}
		}
	}
	for _, ip := range []string{"0.0.0.0", "::", "127.0.0.1", "::1", "fe80::9", "169.254.1.2", "224.0.0.251", "ff02::fb", "64:ff9b::7f00:1"} {
		if !blocked(netip.AddrPortFrom(netip.MustParseAddr(ip), 53)) {
			t.Errorf("unsafe destination accepted: %s", ip)
		}
	}
	if !blocked(netip.AddrPort{}) || !blocked(netip.MustParseAddrPort("[2001:db8::2]:0")) {
		t.Error("invalid destination or zero port accepted")
	}
	if blocked(netip.MustParseAddrPort("[64:ff9b::c000:0207]:443")) {
		t.Error("ordinary NAT64 HTTPS must remain available")
	}
}

func TestResolverNamesAreCaseInsensitiveAndLabelBounded(t *testing.T) {
	for _, name := range []string{
		"DNS.Google", "query.dns.google", "test.dns.NEXTDNS.io", "one.one.one.one",
		"dns.quad9.net", "Cloudflare-DNS.com", "use-application-dns.net", "dns.adguard-dns.com",
	} {
		q := testQuery(name, 28)
		original := bytes.Clone(q)
		reply := filter(q, func([]byte) []byte { t.Fatal("protected resolver sent upstream"); return nil })
		if len(reply) != len(q) || !bytes.Equal(reply[:2], q[:2]) ||
			reply[2] != 0x81 || reply[3] != 0x83 || !bytes.Equal(reply[4:], q[4:]) {
			t.Errorf("unexpected NXDOMAIN for %s: %x", name, reply)
		}
		if !bytes.Equal(original, q) {
			t.Fatal("input query mutated")
		}
	}
	for _, name := range []string{"example.com", "notdns.google", "dns.google.example", "mycloudflare-dns.com", "www.youtube.com"} {
		q := testQuery(name, 1)
		calls := 0
		resp := filter(q, func(wire []byte) []byte {
			calls++
			if !bytes.Equal(wire, q) {
				t.Fatal("query changed in transit")
			}
			return testAnswer(wire)
		})
		if calls != 1 || !bytes.Equal(resp, testAnswer(q)) {
			t.Errorf("allowed control %s should go to filtered resolver exactly once", name)
		}
	}
}

func TestMalformedQueriesNeverReachResolver(t *testing.T) {
	good := testQuery("example.org", 1)
	reject := func(q []byte) {
		t.Helper()
		if _, end := question(q); end != 0 {
			t.Fatalf("unexpected valid question %x", q)
		}
		if reply := filter(q, func([]byte) []byte { t.Fatal("unexpected upstream query"); return nil }); reply != nil {
			t.Error("malformed input generated a reply")
		}
		if shortReply(q, 2, false) != nil {
			t.Error("malformed input accepted for synthetic response")
		}
	}
	for n := 0; n < len(good); n++ {
		reject(good[:n])
	}
	for _, change := range []struct {
		offset int
		value  byte
	}{
		{2, 0x81}, {2, 0x09}, {2, 0x03}, {5, 0}, {5, 2}, {7, 1}, {9, 1}, {12, 64}, {12, 0xc0}, {len(good) - 1, 3},
	} {
		bad := bytes.Clone(good)
		bad[change.offset] = change.value
		reject(bad)
	}
	reject(append(bytes.Clone(good), make([]byte, 8193-len(good))...))
	reject(testQuery(strings.Repeat(strings.Repeat("a", 63)+".", 4)+"a", 1))
	maximum := strings.Repeat(strings.Repeat("x", 63)+".", 3) + strings.Repeat("z", 61)
	q := testQuery(maximum, 28)
	if host, end := question(q); end != len(q) || host != maximum {
		t.Error("valid maximum length name rejected")
	}
}

func TestBadResolverAnswersReturnServfail(t *testing.T) {
	q := testQuery("example.com", 1)
	wrongID := testAnswer(q)
	wrongID[0] ^= 0x40
	oversized := append(testAnswer(q), make([]byte, 65536-len(q))...)
	for _, invalid := range [][]byte{nil, {1, 2, 3}, q, wrongID, oversized} {
		reply := filter(q, func([]byte) []byte { return invalid })
		if len(reply) != len(q) || reply[3]&0x0f != 2 || !bytes.Equal(reply[:2], q[:2]) {
			t.Error("invalid upstream reply should be a local SERVFAIL")
		}
	}
	negative := testAnswer(q)
	negative[3] |= 3
	if got := filter(q, func([]byte) []byte { return negative }); !bytes.Equal(got, negative) {
		t.Error("filtered NXDOMAIN must be preserved")
	}
}

func TestShortReplyStripsEDNSAndPreservesClientFlags(t *testing.T) {
	q := testQuery("ExaMple.Com", 28)
	end := len(q)
	q[3] = 0x10
	q[11] = 1
	q = append(q, 0, 0, 41, 4, 208, 0, 0, 0, 0, 0, 0)
	if host, n := question(q); host != "example.com" || n != end {
		t.Fatalf("question %q %d", host, n)
	}
	if got := filter(q, testAnswer); !bytes.Equal(got, testAnswer(q)) {
		t.Error("EDNS query was altered")
	}
	r := shortReply(q, 0, true)
	if len(r) != end || r[2] != 0x83 || r[3] != 0x90 || !bytes.Equal(r[4:12], []byte{0, 1, 0, 0, 0, 0, 0, 0}) ||
		!bytes.Equal(r[12:], q[12:end]) {
		t.Errorf("bad truncated response %x", r)
	}
}
