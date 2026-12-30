package main

import (
	"context"
	"errors"
	"net"
	"os"
	"os/signal"
	"syscall"
	"time"
)

const (
	resolverPort    = "5354"
	resolverAddress = "127.0.0.1:" + resolverPort
	systemAddress   = "127.0.0.53:53"
	checkTimeout    = 8 * time.Second
)

var localBindings = []loopback{{"127.0.0.1", "4"}}

func localConfig() net.ListenConfig { return net.ListenConfig{} }

func retryUDP(err error) bool {
	return errors.Is(err, syscall.ECONNREFUSED)
}

func retryTCP(err error) bool {
	return errors.Is(err, syscall.ECONNABORTED) || errors.Is(err, syscall.ECONNRESET)
}

// Type=notify reports readiness only after both loopback sockets are bound.
// No upstream request is required at boot, when networking may not be ready.
func notifyReady(socket string) error {
	if socket == "" {
		return nil // foreground operation outside systemd
	}
	if socket[0] != '/' && socket[0] != '@' {
		return errDNS
	}
	c, err := net.DialTimeout("unixgram", socket, time.Second)
	if err != nil {
		return err
	}
	defer c.Close()
	if err = c.SetWriteDeadline(time.Now().Add(time.Second)); err != nil {
		return err
	}
	_, err = c.Write([]byte("READY=1"))
	return err
}

func serve(ctx context.Context, port, notify string) bool {
	s, err := localStart(port, resolve)
	if err != nil {
		return false
	}
	defer s.close()
	if notifyReady(notify) != nil {
		return false
	}
	select {
	case <-s.failed:
		return false
	case <-ctx.Done():
		return true
	}
}

func run(args []string) int {
	if len(args) != 1 {
		return 2
	}
	var ok bool
	if args[0] == "--service" {
		ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
		defer stop()
		ok = serve(ctx, resolverPort, os.Getenv("NOTIFY_SOCKET"))
	} else {
		ctx, cancel := context.WithTimeout(context.Background(), checkTimeout)
		defer cancel()
		switch args[0] {
		case "--probe":
			ok = probe(ctx)
		case "--check":
			ok = checkResolver(ctx, resolverAddress, resolverAddress)
		case "--verify":
			ok = checkResolver(ctx, systemAddress, systemAddress)
		default:
			return 2
		}
	}
	if !ok {
		return 1
	}
	return 0
}

func main() { os.Exit(run(os.Args[1:])) }
