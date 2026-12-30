//go:build windows || linux

package main

import (
	"context"
	"encoding/binary"
	"io"
	"net"
	"sync"
	"time"
)

type loopback struct{ ip, version string }

type localLookup func(context.Context, []byte) ([]byte, error)

type localServer struct {
	ctx    context.Context
	cancel context.CancelFunc
	lookup localLookup
	udp    []*net.UDPConn
	tcp    []*net.TCPListener
	// Idle TCP connections must not exhaust UDP capacity, or vice versa.
	datagrams chan struct{}
	streams   chan struct{}
	failed    chan struct{}
	wg        sync.WaitGroup
}

func localStart(port string, lookup localLookup) (*localServer, error) {
	ctx, cancel := context.WithCancel(context.Background())
	s := &localServer{
		ctx: ctx, cancel: cancel, lookup: lookup, failed: make(chan struct{}, 1),
		datagrams: make(chan struct{}, 96), streams: make(chan struct{}, 32),
	}
	config := localConfig()
	for _, family := range localBindings {
		addr := net.JoinHostPort(family.ip, port)
		u, err := config.ListenPacket(ctx, "udp"+family.version, addr)
		if err != nil {
			s.close()
			return nil, err
		}
		s.udp = append(s.udp, u.(*net.UDPConn))
		t, err := config.Listen(ctx, "tcp"+family.version, addr)
		if err != nil {
			s.close()
			return nil, err
		}
		s.tcp = append(s.tcp, t.(*net.TCPListener))
	}
	// Start together only after all binds succeed.
	for _, u := range s.udp {
		s.wg.Go(func() { s.serveUDP(u) })
	}
	for _, t := range s.tcp {
		s.wg.Go(func() { s.serveTCP(t) })
	}
	return s, nil
}

func (s *localServer) close() {
	s.cancel()
	for _, u := range s.udp {
		u.Close()
	}
	for _, t := range s.tcp {
		t.Close()
	}
	s.wg.Wait()
}

func (s *localServer) listenerFailed() {
	if s.ctx.Err() == nil {
		select {
		case s.failed <- struct{}{}:
		default:
		}
	}
}

// Include only the original validated question. Never cut a resource record or
// copy OPT data, response counts or a stale authenticated-data bit into an error.
func localShort(query []byte, end int, truncated bool) []byte {
	reply := make([]byte, end)
	copy(reply[0:2], query)
	reply[2] = 0x80 | (query[2] & 1)    // QR, RD
	reply[3] = 0x80 | (query[3] & 0x10) // RA, CD
	reply[5] = 1
	copy(reply[12:], query[12:end])
	if truncated {
		reply[2] |= 2 // TC: retry the complete query over TCP.
	} else {
		reply[3] |= 2 // SERVFAIL
	}
	return reply
}

func (s *localServer) answer(query []byte, udp bool) []byte {
	q, err := parseQuery(query)
	if err != nil {
		return nil
	}
	ctx, cancel := context.WithTimeout(s.ctx, 7*time.Second)
	defer cancel()
	reply, err := s.lookup(ctx, query)
	if err != nil || ctx.Err() != nil || len(reply) < 12 || len(reply) > 65535 ||
		reply[0] != query[0] || reply[1] != query[1] || reply[2]&0x80 == 0 {
		return localShort(query, q.end, false)
	}
	if udp && len(reply) > q.udpSize {
		return localShort(query, q.end, true)
	}
	return reply
}

func (s *localServer) serveUDP(u *net.UDPConn) {
	buffer := make([]byte, 65535)
	for {
		n, peer, err := u.ReadFromUDPAddrPort(buffer)
		if err != nil {
			if retryUDP(err) {
				continue
			}
			s.listenerFailed()
			return
		}
		if !peer.Addr().IsLoopback() || peer.Port() == 0 || n < 17 {
			continue
		}
		select {
		case s.datagrams <- struct{}{}:
			query := append([]byte(nil), buffer[:n]...)
			s.wg.Go(func() {
				defer func() { <-s.datagrams }()
				if result := s.answer(query, true); result != nil {
					u.WriteToUDPAddrPort(result, peer)
				}
			})
		default:
			if q, err := parseQuery(buffer[:n]); err == nil {
				u.WriteToUDPAddrPort(localShort(buffer[:n], q.end, false), peer)
			}
		}
	}
}

func (s *localServer) serveTCP(listener *net.TCPListener) {
	for {
		c, err := listener.AcceptTCP()
		if err != nil {
			if retryTCP(err) {
				continue
			}
			s.listenerFailed()
			return
		}
		if !c.RemoteAddr().(*net.TCPAddr).IP.IsLoopback() {
			c.Close()
			continue
		}
		select {
		case s.streams <- struct{}{}:
			s.wg.Go(func() {
				defer func() { <-s.streams }()
				s.handleTCP(c)
			})
		default:
			c.Close()
		}
	}
}

func (s *localServer) handleTCP(c *net.TCPConn) {
	defer c.Close()
	stop := context.AfterFunc(s.ctx, func() { c.Close() })
	defer stop()
	var size [2]byte
	for s.ctx.Err() == nil {
		c.SetReadDeadline(time.Now().Add(10 * time.Second))
		if _, err := io.ReadFull(c, size[:]); err != nil {
			return
		}
		n := binary.BigEndian.Uint16(size[:])
		if n < 17 {
			return
		}
		query := make([]byte, n)
		if _, err := io.ReadFull(c, query); err != nil {
			return
		}
		reply := s.answer(query, false)
		if reply == nil {
			return
		}
		binary.BigEndian.PutUint16(size[:], uint16(len(reply)))
		c.SetWriteDeadline(time.Now().Add(3 * time.Second))
		packet := net.Buffers{size[:], reply}
		if _, err := packet.WriteTo(c); err != nil {
			return
		}
	}
}
