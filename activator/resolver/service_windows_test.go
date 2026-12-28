package main

import (
	"bytes"
	"context"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"os"
	"reflect"
	"testing"
	"time"
)

// All listeners use ephemeral ports. Only the opt-in test contacts providers.
func TestLocalLiveFamily(t *testing.T) {
	if os.Getenv("SITR_LIVE_DOH") != "1" {
		t.Skip("optional local listener with live DNS")
	}
	server, err := localStart("0", resolve)
	if err != nil {
		t.Fatal(err)
	}
	defer server.close()
	for _, listener := range server.udp {
		client := localTestConnect(t, listener.LocalAddr())
		for i, host := range []string{"example.org", "www.google.com", "badexample.com", "nudity.testcategory.com"} {
			request := domainQuestion(host)
			request[0], request[1] = 87, byte(i+1)
			if err := client.SetDeadline(time.Now().Add(8 * time.Second)); err != nil {
				t.Fatal(err)
			}
			if _, err := client.Write(request); err != nil {
				t.Fatal(err)
			}
			response := make([]byte, 512)
			n, err := client.Read(response)
			if err != nil || n < 12 || !bytes.Equal(request[:2], response[:2]) {
				t.Fatalf("missing or mismatched response for %s: %v", host, err)
			}
			value, err := inspectReply(request, response[:n])
			if err != nil || i == 0 && value != allowed || i == 1 && value != safeSearch ||
				i > 1 && response[3]&15 != 3 {
				t.Fatalf("unexpected response for %s, verdict %d, rcode %d: %v", host, value, response[3]&15, err)
			}
		}
	}
}

func localTestReply(_ context.Context, query []byte) ([]byte, error) {
	reply := bytes.Clone(query)
	reply[2], reply[3] = 0x81, 0x80
	return reply, nil
}

func localTestConnect(t *testing.T, addr net.Addr) net.Conn {
	t.Helper()
	c, err := net.DialTimeout(addr.Network(), addr.String(), 2*time.Second)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { c.Close() })
	if err := c.SetDeadline(time.Now().Add(3 * time.Second)); err != nil {
		t.Fatal(err)
	}
	return c
}

func TestLocalRunTransitions(t *testing.T) {
	for _, accept := range []bool{true, false} {
		stop := make(chan struct{})
		close(stop)
		var states []uint32
		var exit uint32
		localRun(stop, func(state, code uint32) bool {
			states = append(states, state)
			exit = code
			return state != scmRunning || accept
		}, "0", localTestReply)
		if !reflect.DeepEqual(states, []uint32{scmStarting, scmRunning, scmStopping, scmStopped}) ||
			(exit == 0) != accept {
			t.Fatalf("bad lifecycle %v, code %d", states, exit)
		}
	}
}

func TestLocalListenersAndPersistentTCP(t *testing.T) {
	s, err := localStart("0", localTestReply)
	if err != nil {
		t.Fatal(err)
	}
	defer s.close()
	if len(s.udp) != 2 || len(s.tcp) != 2 {
		t.Fatal("missing socket")
	}
	for i, ip := range []string{"127.0.0.1", "::1"} {
		u, l := s.udp[i], s.tcp[i]
		if u.LocalAddr().(*net.UDPAddr).IP.String() != ip || l.Addr().(*net.TCPAddr).IP.String() != ip {
			t.Fatal("unexpected local binding")
		}
		if other, err := net.ListenPacket("udp", u.LocalAddr().String()); err == nil {
			other.Close()
			t.Fatal("duplicate UDP listener")
		}
		if other, err := net.Listen("tcp", l.Addr().String()); err == nil {
			other.Close()
			t.Fatal("duplicate TCP listener")
		}
		client := localTestConnect(t, u.LocalAddr())
		query := domainQuestion("example.test")
		query[0], query[1] = 1, 42
		if _, err := client.Write(query); err != nil {
			t.Fatal(err)
		}
		buf := make([]byte, 512)
		n, err := client.Read(buf)
		want, _ := localTestReply(context.Background(), query)
		if err != nil || !bytes.Equal(buf[:n], want) {
			t.Fatalf("UDP reply mismatch, error %v", err)
		}
		stream := localTestConnect(t, l.Addr())
		for id := byte(10); id < 12; id++ {
			query[1] = id
			frame := binary.BigEndian.AppendUint16(nil, uint16(len(query)))
			frame = append(frame, query...)
			if _, err := stream.Write(frame); err != nil {
				t.Fatal(err)
			}
			if _, err := io.ReadFull(stream, buf[:len(frame)]); err != nil {
				t.Fatal(err)
			}
			want, _ = localTestReply(context.Background(), query)
			if int(word(buf)) != len(want) || !bytes.Equal(buf[2:len(frame)], want) {
				t.Fatal("TCP frame or transaction mismatch")
			}
		}
	}
}

func TestLocalResponseBoundaries(t *testing.T) {
	query := domainQuestion("example.test")
	query[0], query[1] = 5, 22
	edns := append(bytes.Clone(query), 0, 0, 41, 0x10, 0, 0, 0, 0, 0, 0, 0)
	edns[11] = 1
	var size int
	s := &localServer{ctx: context.Background(), lookup: func(ctx context.Context, data []byte) ([]byte, error) {
		if size == 0 {
			return nil, errors.New("unavailable")
		}
		result := make([]byte, size)
		copy(result, data)
		result[2] |= 0x80
		return result, nil
	}}
	for _, tt := range []struct {
		packet []byte
		udp    bool
		length int
	}{
		{query, true, 512}, {query, true, 513}, {edns, true, 1232},
		{edns, true, 1233}, {edns, false, 4096}, {edns, true, 0}, {edns, false, 0},
	} {
		size = tt.length
		got := s.answer(tt.packet, tt.udp)
		if size == 0 || (tt.udp && (size == 513 || size == 1233)) {
			want := bytes.Clone(query)
			if size == 0 {
				want[2], want[3] = 0x81, 0x82
			} else {
				want[2], want[3] = 0x83, 0x80
			}
			if !bytes.Equal(got, want) {
				t.Fatalf("bad DNS short response for size %d", size)
			}
		} else if len(got) != size {
			t.Fatalf("response length %d, expected %d", len(got), size)
		}
	}
	s.lookup = func(context.Context, []byte) ([]byte, error) {
		t.Fatal("bad query reached resolver")
		return nil, nil
	}
	query[2] |= 0x80
	if s.answer(query, true) != nil || s.answer(nil, false) != nil {
		t.Fatal("malformed traffic must not receive a reply")
	}
}

func TestLocalOverloadAndCancellation(t *testing.T) {
	started := make(chan struct{}, 1)
	s, err := localStart("0", func(ctx context.Context, q []byte) ([]byte, error) {
		started <- struct{}{}
		<-ctx.Done()
		return nil, ctx.Err()
	})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(s.close)
	for len(s.datagrams) < cap(s.datagrams) {
		s.datagrams <- struct{}{}
	}
	client := localTestConnect(t, s.udp[0].LocalAddr())
	query := domainQuestion("example.test")
	if _, err := client.Write(query); err != nil {
		t.Fatal(err)
	}
	var buf [512]byte
	n, err := client.Read(buf[:])
	if err != nil || n != len(query) || buf[3]&15 != 2 || len(started) != 0 {
		t.Fatalf("overload must return SERVFAIL, error %v", err)
	}
	<-s.datagrams
	if _, err := client.Write(query); err != nil {
		t.Fatal(err)
	}
	select {
	case <-started:
	case <-time.After(3 * time.Second):
		t.Fatal("resolver did not receive request")
	}
	idle := localTestConnect(t, s.tcp[0].Addr())
	if _, err := idle.Write([]byte{0}); err != nil {
		t.Fatal(err)
	}
	begin := time.Now()
	s.close()
	if time.Since(begin) > 2*time.Second || len(s.failed) != 0 {
		t.Fatal("shutdown must cancel upstream and incomplete TCP reads")
	}
}
