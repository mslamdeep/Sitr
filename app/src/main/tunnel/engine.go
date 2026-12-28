// Sitr forwards only packets from Android's consented TUN. No listeners or remote control.
package main

import (
	"context"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"net/netip"
	"os"
	"runtime"
	"sync"
	"syscall"
	"time"

	"gvisor.dev/gvisor/pkg/buffer"
	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
	"gvisor.dev/gvisor/pkg/tcpip/header"
	"gvisor.dev/gvisor/pkg/tcpip/link/channel"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv4"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv6"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
	"gvisor.dev/gvisor/pkg/tcpip/transport/tcp"
	"gvisor.dev/gvisor/pkg/tcpip/transport/udp"
	"gvisor.dev/gvisor/pkg/waiter"
)

type engine struct {
	ctx      context.Context
	cancel   context.CancelFunc
	link     *channel.Endpoint
	stack    *stack.Stack
	tun      *os.File
	dns      func([]byte) []byte
	exempt   func(int) bool
	budget   chan struct{}
	stopOnce sync.Once
	flowMu   sync.Mutex
	epoch    context.Context
	reset    context.CancelFunc
}

func start(f *os.File, protect func(int) bool, resolve func([]byte) []byte) (*engine, error) {
	ctx, cancel := context.WithCancel(context.Background())
	e := &engine{ctx: ctx, cancel: cancel, tun: f, dns: resolve, exempt: protect, budget: make(chan struct{}, 600)}
	e.epoch, e.reset = context.WithCancel(ctx)
	s := stack.New(stack.Options{NetworkProtocols: []stack.NetworkProtocolFactory{ipv4.NewProtocol, ipv6.NewProtocol},
		TransportProtocols: []stack.TransportProtocolFactory{tcp.NewProtocol, udp.NewProtocol}})
	e.stack = s
	e.link = channel.New(512, 1500, "")
	s.SetTransportProtocolHandler(tcp.ProtocolNumber, tcp.NewForwarder(s, 0, 256, e.tcp).HandlePacket)
	s.SetTransportProtocolHandler(udp.ProtocolNumber, udp.NewForwarder(s, e.udp).HandlePacket)
	if s.CreateNIC(1, e.link) != nil || s.SetPromiscuousMode(1, true) != nil || s.SetSpoofing(1, true) != nil {
		e.close()
		return nil, errors.New("local interface unavailable")
	}
	s.SetRouteTable([]tcpip.Route{{Destination: header.IPv4EmptySubnet, NIC: 1}, {Destination: header.IPv6EmptySubnet, NIC: 1}})
	go e.read()
	go e.write()
	return e, nil
}

func (e *engine) close() {
	e.stopOnce.Do(func() {
		e.cancel()
		e.tun.Close()
		e.stack.Close()
		go e.stack.Wait()
	})
}
func (e *engine) networkChanged() {
	e.flowMu.Lock()
	defer e.flowMu.Unlock()
	e.reset()
	e.epoch, e.reset = context.WithCancel(e.ctx)
}
func (e *engine) session() context.Context {
	e.flowMu.Lock()
	defer e.flowMu.Unlock()
	return e.epoch
}
func (e *engine) read() {
	defer e.close()
	for e.ctx.Err() == nil {
		b := make([]byte, 1500)
		n, err := e.tun.Read(b)
		if err != nil {
			return
		}
		if n < 20 {
			continue
		}
		p := ipv4.ProtocolNumber
		if b[0]>>4 == 6 {
			p = ipv6.ProtocolNumber
		} else if b[0]>>4 != 4 {
			continue
		}
		pkt := stack.NewPacketBuffer(stack.PacketBufferOptions{Payload: buffer.MakeWithData(b[:n])})
		e.link.InjectInbound(p, pkt)
		pkt.DecRef()
	}
}
func (e *engine) write() {
	defer e.close()
	for {
		p := e.link.ReadContext(e.ctx)
		if p == nil {
			return
		}
		v := p.ToView()
		p.DecRef()
		_, err := e.tun.Write(v.AsSlice())
		v.Release()
		if err != nil && !errors.Is(err, syscall.ENOBUFS) {
			return
		}
	}
}
func (e *engine) dial(ctx context.Context, protocol string, addr netip.AddrPort) (net.Conn, error) {
	dial := net.Dialer{Timeout: 10 * time.Second, KeepAlive: 90 * time.Second, Control: func(_, _ string, fd syscall.RawConn) error {
		ok := false
		err := fd.Control(func(n uintptr) { ok = e.exempt(int(n)) })
		if err != nil {
			return err
		}
		if !ok {
			return errors.New("cannot bind protected socket")
		}
		return nil
	}}
	return dial.DialContext(ctx, protocol, addr.String())
}
func (e *engine) take() bool {
	if e.ctx.Err() != nil {
		return false
	}
	select {
	case e.budget <- struct{}{}:
		return true
	default:
		return false
	}
}
func (e *engine) release() { <-e.budget }

func (e *engine) tcp(req *tcp.ForwarderRequest) {
	dst := req.ID().Local
	if blocked(dst) || !e.take() {
		req.Complete(true)
		return
	}
	defer e.release()
	var w waiter.Queue
	ep, err := req.CreateEndpoint(&w)
	req.Complete(err != nil)
	if err != nil {
		return
	}
	local := gonet.NewTCPConn(&w, ep)
	defer local.Close()
	ctx := e.session()
	if dst.Port() == 53 {
		for ctx.Err() == nil {
			local.SetDeadline(time.Now().Add(20 * time.Second))
			var head [2]byte
			if _, err := io.ReadFull(local, head[:]); err != nil {
				return
			}
			n := binary.BigEndian.Uint16(head[:])
			if n < 12 || n > 8192 {
				return
			}
			buf := make([]byte, n)
			if _, err := io.ReadFull(local, buf); err != nil {
				return
			}
			reply := filter(buf, e.dns)
			if len(reply) == 0 {
				return
			}
			binary.BigEndian.PutUint16(head[:], uint16(len(reply)))
			if _, err := local.Write(head[:]); err != nil {
				return
			}
			if _, err := local.Write(reply); err != nil {
				return
			}
		}
		return
	}
	remote, problem := e.dial(ctx, "tcp", dst)
	if problem != nil {
		return
	}
	defer remote.Close()
	stop := context.AfterFunc(ctx, func() { remote.Close(); local.Close() })
	defer stop()
	finished := make(chan struct{})
	go func() {
		_, err := io.Copy(remote, local)
		if half, ok := remote.(*net.TCPConn); ok {
			half.CloseWrite()
		}
		if err != nil {
			remote.Close()
		}
		close(finished)
	}()
	_, problem = io.Copy(local, remote)
	local.CloseWrite()
	if problem == nil {
		local.SetReadDeadline(time.Now().Add(10 * time.Second))
		remote.SetWriteDeadline(time.Now().Add(10 * time.Second))
		<-finished
	}
}
func (e *engine) udp(req *udp.ForwarderRequest) bool {
	dst := req.ID().Local
	if blocked(dst) || !e.take() {
		return false
	}
	var w waiter.Queue
	ep, err := req.CreateEndpoint(&w)
	if err != nil {
		e.release()
		return false
	}
	local := gonet.NewUDPConn(&w, ep)
	ctx := e.session()
	go func() {
		defer e.release()
		defer local.Close()
		if dst.Port() == 53 {
			buf := make([]byte, 8192)
			for ctx.Err() == nil {
				local.SetReadDeadline(time.Now().Add(3 * time.Second))
				n, err := local.Read(buf)
				if err != nil {
					return
				}
				r := filter(buf[:n], e.dns)
				if len(r) > 1452 {
					r = shortReply(buf[:n], 0, true)
				}
				if len(r) != 0 {
					if _, err := local.Write(r); err != nil {
						return
					}
				}
			}
			return
		}
		remote, problem := e.dial(ctx, "udp", dst)
		if problem != nil {
			return
		}
		defer remote.Close()
		stop := context.AfterFunc(ctx, func() { remote.Close(); local.Close() })
		defer stop()
		go pumpDatagrams(remote, local)
		pumpDatagrams(local, remote)
	}()
	return true
}

var datagrams = sync.Pool{New: func() any { return make([]byte, 65535) }}

func pumpDatagrams(from, to net.Conn) {
	b := datagrams.Get().([]byte)
	defer datagrams.Put(b)
	defer from.Close()
	defer to.Close()
	for {
		expiry := time.Now().Add(75 * time.Second)
		from.SetDeadline(expiry)
		to.SetDeadline(expiry)
		n, err := from.Read(b)
		if err != nil {
			return
		}
		if _, err = to.Write(b[:n]); err != nil {
			return
		}
	}
}
func main() {}
func init() { runtime.GOMAXPROCS(2) }
