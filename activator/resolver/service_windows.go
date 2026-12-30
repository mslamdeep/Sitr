package main

import (
	"context"
	"errors"
	"net"
	"os"
	"runtime"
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

var localBindings = []loopback{{"127.0.0.1", "4"}, {"::1", "6"}}

func localConfig() net.ListenConfig { return net.ListenConfig{Control: localExclusive} }

func retryUDP(err error) bool {
	// Winsock may report ICMP rejection after a local client closes.
	return errors.Is(err, syscall.WSAECONNRESET) || errors.Is(err, syscall.Errno(10052))
}

func retryTCP(err error) bool {
	return errors.Is(err, syscall.WSAECONNABORTED) || errors.Is(err, syscall.WSAECONNRESET)
}
