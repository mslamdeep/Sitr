package main

import (
	"context"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"os"
	"runtime"
	"sync"
	"syscall"
	"time"
	"unsafe"
)

// No foreground resolver mode. Only the SCM entry point may start listeners.
func main() {
	if len(os.Args) != 2 {
		os.Exit(2)
	}
	switch os.Args[1] {
	case "--service":
		if !scmDispatch() {
			os.Exit(1)
		}
	case "--probe":
		ctx, cancel := context.WithTimeout(context.Background(), 8*time.Second)
		ok := probe(ctx)
		cancel()
		if !ok {
			os.Exit(1)
		}
	default:
		os.Exit(2)
	}
}

// Win32 SERVICE_STATUS. The SCM owns the status handle and releases it on STOPPED.
type scmStatus struct {
	serviceType, state, accepts, exitCode, specific, checkpoint, waitHint uint32
}

const (
	scmStopped    = 1
	scmStarting   = 2
	scmStopping   = 3
	scmRunning    = 4
	scmOwnProcess = 0x10
)

func scmDispatch() bool {
	dll := syscall.NewLazyDLL("advapi32.dll")
	dispatch := dll.NewProc("StartServiceCtrlDispatcherW")
	register := dll.NewProc("RegisterServiceCtrlHandlerExW")
	setStatus := dll.NewProc("SetServiceStatus")
	name, _ := syscall.UTF16PtrFromString("SitrFamilyDNS")
	stop := make(chan struct{}, 1)
	handler := syscall.NewCallback(func(control, event, data, opaque uintptr) uintptr {
		switch control {
		case 1, 5: // SERVICE_CONTROL_STOP, SERVICE_CONTROL_SHUTDOWN
			select {
			case stop <- struct{}{}:
			default:
			}
		case 4: // SERVICE_CONTROL_INTERROGATE does not change state.
		default:
			return 120 // ERROR_CALL_NOT_IMPLEMENTED
		}
		return 0
	})
	entry := syscall.NewCallback(func(argc, argv uintptr) uintptr {
		handle, _, _ := register.Call(uintptr(unsafe.Pointer(name)), handler, 0)
		if handle == 0 {
			return 0
		}
		localRun(stop, func(state, code uint32) bool {
			// Only the initial user-approved start passes an extra SCM argument.
			// Verify TLS from the service account before reporting readiness.
			// At boot the network may not yet be up, so bind and wait for DNS.
			if state == scmRunning && argc > 1 {
				ctx, cancel := context.WithTimeout(context.Background(), 8*time.Second)
				defer cancel()
				if !probe(ctx) {
					return false
				}
			}
			status := scmStatus{serviceType: scmOwnProcess, state: state, exitCode: code}
			switch state {
			case scmStarting, scmStopping:
				status.checkpoint, status.waitHint = 1, 10000
			case scmRunning:
				status.accepts = 1 | 4 // SERVICE_ACCEPT_STOP | SERVICE_ACCEPT_SHUTDOWN
			}
			ok, _, _ := setStatus.Call(handle, uintptr(unsafe.Pointer(&status)))
			return ok != 0
		}, "53", resolve)
		return 0
	})
	// SERVICE_TABLE_ENTRYW requires a final all-zero entry.
	table := [2]struct {
		name *uint16
		proc uintptr
	}{{name, entry}, {}}
	ok, _, _ := dispatch.Call(uintptr(unsafe.Pointer(&table[0])))
	runtime.KeepAlive(table)
	return ok != 0
}

type localLookup func(context.Context, []byte) ([]byte, error)

func localRun(stop <-chan struct{}, report func(uint32, uint32) bool, port string, lookup localLookup) {
	const generalFailure = 31 // ERROR_GEN_FAILURE
	if !report(scmStarting, 0) {
		report(scmStopped, generalFailure)
		return
	}
	server, err := localStart(port, lookup)
	if err != nil {
		code := syscall.Errno(generalFailure)
		if !errors.As(err, &code) {
			code = generalFailure
		}
		report(scmStopped, uint32(code))
		return
	}
	var exit uint32
	if !report(scmRunning, 0) {
		exit = generalFailure
	} else {
		select {
		case <-stop:
		case <-server.failed:
			exit = generalFailure
		}
	}
	report(scmStopping, 0)
	server.close()
	report(scmStopped, exit)
}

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

// SO_EXCLUSIVEADDRUSE must be set before bind on every Winsock socket.
func localExclusive(_, _ string, raw syscall.RawConn) error {
	var sockErr error
	err := raw.Control(func(fd uintptr) {
		sockErr = syscall.SetsockoptInt(syscall.Handle(fd), syscall.SOL_SOCKET, ^syscall.SO_REUSEADDR, 1)
	})
	if err != nil {
		return err
	}
	return sockErr
}

func localStart(port string, lookup localLookup) (*localServer, error) {
	ctx, cancel := context.WithCancel(context.Background())
	s := &localServer{
		ctx: ctx, cancel: cancel, lookup: lookup, failed: make(chan struct{}, 1),
		datagrams: make(chan struct{}, 96), streams: make(chan struct{}, 32),
	}
	config := net.ListenConfig{Control: localExclusive}
	for _, family := range []struct{ ip, version string }{{"127.0.0.1", "4"}, {"::1", "6"}} {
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
	// Start together only after all four binds succeed.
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
			// Windows can report ICMP rejection after a local client closes.
			if errors.Is(err, syscall.WSAECONNRESET) || errors.Is(err, syscall.Errno(10052)) {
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
			if errors.Is(err, syscall.WSAECONNABORTED) || errors.Is(err, syscall.WSAECONNRESET) {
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
