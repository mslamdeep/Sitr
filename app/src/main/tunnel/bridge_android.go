//go:build android && cgo

package main

/*
#include <stdlib.h>
int protect_fd(int);
int dns_exchange(void*, int, void*, int);
*/
import "C"
import (
	"os"
	"sync"
	"unsafe"
)

var lock sync.RWMutex
var current *engine

func exempt(fd int) bool { return C.protect_fd(C.int(fd)) == 1 }
func resolve(q []byte) []byte {
	reply := make([]byte, 65535)
	n := int(C.dns_exchange(unsafe.Pointer(&q[0]), C.int(len(q)), unsafe.Pointer(&reply[0]), C.int(len(reply))))
	if n < 12 || n > len(reply) {
		return nil
	}
	return reply[:n]
}

//export SitrStart
func SitrStart(fd C.int) C.int {
	lock.Lock()
	defer lock.Unlock()
	f := os.NewFile(uintptr(fd), "Sitr")
	if f == nil {
		return 0
	}
	if current != nil {
		f.Close()
		return 0
	}
	e, err := start(f, exempt, resolve)
	if err != nil {
		return 0
	}
	current = e
	return 1
}

//export SitrAlive
func SitrAlive() C.int {
	lock.RLock()
	defer lock.RUnlock()
	if current != nil && current.ctx.Err() == nil {
		return 1
	}
	return 0
}

//export SitrNetworkChanged
func SitrNetworkChanged() {
	lock.RLock()
	defer lock.RUnlock()
	if current != nil {
		current.networkChanged()
	}
}

//export SitrStop
func SitrStop() {
	lock.Lock()
	defer lock.Unlock()
	if current != nil {
		current.close()
		current = nil
	}
}
