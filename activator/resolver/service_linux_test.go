package main

import (
	"context"
	"net"
	"path/filepath"
	"testing"
	"time"
)

func TestLinuxResolverInterface(t *testing.T) {
	for _, args := range [][]string{nil, {"--help"}, {"--service", "0.0.0.0:5354"}, {"--check", "127.1"}, {"--verify", "localhost"}} {
		if run(args) != 2 {
			t.Fatalf("accepted invalid arguments %q", args)
		}
	}
	if resolverAddress != "127.0.0.1:5354" || systemAddress != "127.0.0.53:53" ||
		len(localBindings) != 1 || localBindings[0] != (loopback{"127.0.0.1", "4"}) {
		t.Fatal("unexpected Linux resolver endpoints")
	}
	if checkTimeout != 8*time.Second {
		t.Fatal("unexpected health check budget")
	}
}

func TestLinuxReadyAndStop(t *testing.T) {
	path := filepath.Join(t.TempDir(), "notify")
	receiver, err := net.ListenPacket("unixgram", path)
	if err != nil {
		t.Fatal(err)
	}
	defer receiver.Close()
	ctx, cancel := context.WithTimeout(t.Context(), 5*time.Second)
	defer cancel()
	result := make(chan bool, 1)
	go func() { result <- serve(ctx, "0", path) }()
	msg := make([]byte, 64)
	receiver.SetReadDeadline(time.Now().Add(3 * time.Second))
	n, _, err := receiver.ReadFrom(msg)
	if err != nil || string(msg[:n]) != "READY=1" {
		t.Fatalf("bad readiness %q: %v", msg[:n], err)
	}
	cancel()
	select {
	case ok := <-result:
		if !ok {
			t.Fatal("normal shutdown failed")
		}
	case <-time.After(2 * time.Second):
		t.Fatal("resolver did not stop")
	}
	if serve(ctx, "0", path+".missing") {
		t.Fatal("ignored unreachable notification socket")
	}
}

func TestLinuxBusyPortDoesNotStart(t *testing.T) {
	// A failed TCP bind must also release the UDP socket.
	l, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer l.Close()
	_, port, err := net.SplitHostPort(l.Addr().String())
	if err != nil {
		t.Fatal(err)
	}
	c, err := net.ListenPacket("udp4", l.Addr().String())
	if err != nil {
		t.Skip("ephemeral UDP port already in use")
	}
	c.Close()
	if s, err := localStart(port, resolve); err == nil {
		s.close()
		t.Fatal("bound a busy port")
	}
	c, err = net.ListenPacket("udp4", l.Addr().String())
	if err != nil {
		t.Fatalf("UDP socket leaked: %v", err)
	}
	c.Close()
}
