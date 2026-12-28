package main

import (
	"bytes"
	"context"
	"encoding/binary"
	"io"
	"net"
	"net/netip"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
	"gvisor.dev/gvisor/pkg/tcpip/header"
	"gvisor.dev/gvisor/pkg/tcpip/link/channel"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv4"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv6"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
	"gvisor.dev/gvisor/pkg/tcpip/transport/tcp"
	"gvisor.dev/gvisor/pkg/tcpip/transport/udp"
)

// Exercise the real transport handlers without a device or external network.
// Two in-memory netstacks exchange only raw packets. The fake DNS resolver never
// opens sockets. Any unexpected attempt to create a protected socket fails.
type testWire struct {
	client            *stack.Stack
	upstream, sockets atomic.Int32
	accepted          chan bool
}

func testNetwork(t *testing.T, resolve func([]byte) []byte) *testWire {
	t.Helper()
	ctx, cancel := context.WithCancel(context.Background())
	create := func() (*stack.Stack, *channel.Endpoint) {
		s := stack.New(stack.Options{
			NetworkProtocols:   []stack.NetworkProtocolFactory{ipv4.NewProtocol, ipv6.NewProtocol},
			TransportProtocols: []stack.TransportProtocolFactory{tcp.NewProtocol, udp.NewProtocol},
		})
		link := channel.New(64, 1500, "")
		if err := s.CreateNIC(1, link); err != nil {
			t.Fatal(err)
		}
		s.SetRouteTable([]tcpip.Route{{Destination: header.IPv4EmptySubnet, NIC: 1}, {Destination: header.IPv6EmptySubnet, NIC: 1}})
		return s, link
	}
	client, left := create()
	router, right := create()
	var bridge sync.WaitGroup
	wire := &testWire{client: client, accepted: make(chan bool, 16)}
	t.Cleanup(func() {
		cancel()
		bridge.Wait()
		client.Close()
		router.Close()
		client.Wait()
		router.Wait()
		left.Close()
		right.Close()
		if n := wire.sockets.Load(); n != 0 {
			t.Errorf("unexpected protected socket attempts: %d", n)
		}
	})
	for _, local := range []tcpip.ProtocolAddress{
		{Protocol: ipv4.ProtocolNumber, AddressWithPrefix: netip.MustParsePrefix("192.0.2.1/32")},
		{Protocol: ipv6.ProtocolNumber, AddressWithPrefix: netip.MustParsePrefix("2001:db8:5349::1/128")},
	} {
		if err := client.AddProtocolAddress(1, local, stack.AddressProperties{}); err != nil {
			t.Fatal(err)
		}
	}
	if err := router.SetPromiscuousMode(1, true); err != nil {
		t.Fatal(err)
	}
	if err := router.SetSpoofing(1, true); err != nil {
		t.Fatal(err)
	}
	e := &engine{ctx: ctx, cancel: cancel, epoch: ctx, stack: router, link: right, budget: make(chan struct{}, 16),
		dns:    func(q []byte) []byte { wire.upstream.Add(1); return resolve(q) },
		exempt: func(int) bool { wire.sockets.Add(1); return false },
	}
	router.SetTransportProtocolHandler(tcp.ProtocolNumber, tcp.NewForwarder(router, 0, 16, e.tcp).HandlePacket)
	router.SetTransportProtocolHandler(udp.ProtocolNumber, udp.NewForwarder(router, func(req *udp.ForwarderRequest) bool {
		ok := e.udp(req)
		select {
		case wire.accepted <- ok:
		case <-ctx.Done():
		}
		return ok
	}).HandlePacket)
	relay := func(from, to *channel.Endpoint) {
		defer bridge.Done()
		for {
			original := from.ReadContext(ctx)
			if original == nil {
				return
			}
			packet := stack.NewPacketBuffer(stack.PacketBufferOptions{Payload: original.ToBuffer()})
			to.InjectInbound(original.NetworkProtocolNumber, packet)
			packet.DecRef()
			original.DecRef()
		}
	}
	bridge.Add(2)
	go relay(left, right)
	go relay(right, left)
	return wire
}

func destination(ip string, port uint16) (tcpip.FullAddress, tcpip.NetworkProtocolNumber) {
	addr := netip.MustParseAddr(ip)
	proto := tcpip.NetworkProtocolNumber(ipv4.ProtocolNumber)
	if addr.Is6() {
		proto = ipv6.ProtocolNumber
	}
	return tcpip.FullAddress{NIC: 1, Addr: addr, Port: port}, proto
}

func (w *testWire) exchange(t *testing.T, transport, ip string, q []byte) []byte {
	t.Helper()
	target, proto := destination(ip, 53)
	var c net.Conn
	var err error
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	if transport == "tcp" {
		c, err = gonet.DialContextTCP(ctx, w.client, target, proto)
	} else {
		c, err = gonet.DialUDP(w.client, nil, &target, proto)
	}
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	if err := c.SetDeadline(time.Now().Add(3 * time.Second)); err != nil {
		t.Fatal(err)
	}
	if transport == "tcp" {
		// Deliberately split the two-byte size field across writes.
		size := binary.BigEndian.AppendUint16(nil, uint16(len(q)))
		if _, err := c.Write(size[:1]); err != nil {
			t.Fatal(err)
		}
		if _, err := c.Write(append(size[1:], q...)); err != nil {
			t.Fatal(err)
		}
		if _, err := io.ReadFull(c, size); err != nil {
			t.Fatal(err)
		}
		reply := make([]byte, binary.BigEndian.Uint16(size))
		if _, err := io.ReadFull(c, reply); err != nil {
			t.Fatal(err)
		}
		return reply
	}
	if _, err := c.Write(q); err != nil {
		t.Fatal(err)
	}
	var reply [2048]byte
	n, err := c.Read(reply[:])
	if err != nil {
		t.Fatal(err)
	}
	return reply[:n]
}

func TestInterceptsPlainDNSOnBothTransportsAndIPFamilies(t *testing.T) {
	for _, protocol := range []string{"udp", "tcp"} {
		for _, target := range []string{"192.0.2.53", "2001:db8:5349::53", "8.8.8.8", "2606:4700:4700::1111"} {
			t.Run(protocol+"/"+target, func(t *testing.T) {
				wire := testNetwork(t, testAnswer)
				good := testQuery("example.org", 28)
				if got := wire.exchange(t, protocol, target, good); !bytes.Equal(got, testAnswer(good)) {
					t.Errorf("bad forwarded response %x", got)
				}
				denied := testQuery("DNS.Google", 1)
				if got := wire.exchange(t, protocol, target, denied); !bytes.Equal(got, shortReply(denied, 3, false)) {
					t.Errorf("bad protected-name response %x", got)
				}
				if n := wire.upstream.Load(); n != 1 {
					t.Errorf("upstream calls: %d", n)
				}
			})
		}
	}
}

func TestEncryptedDNSDeniedBeforeExternalDial(t *testing.T) {
	wire := testNetwork(t, testAnswer)
	for _, access := range []struct {
		ip   string
		port uint16
	}{
		{"192.0.2.20", 853}, {"2001:db8::9", 853}, {"192.0.2.4", 784}, {"2001:db8::4", 8853},
		{"8.8.8.8", 443}, {"2001:4860:4860::8888", 443}, {"64:ff9b::808:808", 443},
	} {
		target, proto := destination(access.ip, access.port)
		ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
		conn, err := gonet.DialContextTCP(ctx, wire.client, target, proto)
		timedOut := ctx.Err() != nil
		cancel()
		if err == nil {
			conn.Close()
			t.Fatalf("TCP connection accepted for %v", access)
		}
		if timedOut {
			t.Fatalf("TCP was not explicitly rejected for %v", access)
		}
		datagram, err := gonet.DialUDP(wire.client, nil, &target, proto)
		if err != nil {
			t.Fatal(err)
		}
		if _, err := datagram.Write([]byte("test")); err != nil {
			datagram.Close()
			t.Fatal(err)
		}
		datagram.Close()
		select {
		case ok := <-wire.accepted:
			if ok {
				t.Fatalf("UDP connection accepted for %v", access)
			}
		case <-time.After(3 * time.Second):
			t.Fatalf("UDP never reached the forwarder for %v", access)
		}
	}
	if wire.upstream.Load() != 0 {
		t.Fatal("encrypted DNS session reached the resolver")
	}
}

func TestOversizeUDPResponseRetriesOverTCP(t *testing.T) {
	q := testQuery("example.com", 28)
	reply := testAnswer(q)
	// Model an EDNS additional record with a large padding option.
	reply[11] = 1
	reply = append(reply, 0, 0, 41, 16, 0, 0, 0, 0, 0, 6, 4, 0, 12, 6, 0)
	reply = append(reply, make([]byte, 1536)...)
	wire := testNetwork(t, func([]byte) []byte { return reply })
	ip := "2001:db8:5349::53"
	if got := wire.exchange(t, "udp", ip, q); !bytes.Equal(got, shortReply(q, 0, true)) {
		t.Fatalf("no UDP truncation flag: %x", got[:min(len(got), 16)])
	}
	if got := wire.exchange(t, "tcp", ip, q); !bytes.Equal(got, reply) {
		t.Fatal("TCP fallback lost the complete answer")
	}
}

func TestFlowBudgetAndNetworkChange(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	e := &engine{ctx: ctx, budget: make(chan struct{}, 1)}
	e.epoch, e.reset = context.WithCancel(ctx)
	first := e.session()
	if !e.take() || e.take() {
		t.Fatal("flow budget was not enforced")
	}
	e.release()
	if !e.take() {
		t.Fatal("flow slot not reusable")
	}
	e.release()
	e.networkChanged()
	if first.Err() == nil || e.session().Err() != nil {
		t.Fatal("network handoff did not replace session")
	}
	cancel()
	if e.take() || e.session().Err() == nil {
		t.Fatal("new flow accepted after cancellation")
	}
}
