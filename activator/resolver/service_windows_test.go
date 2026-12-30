package main

import (
	"reflect"
	"testing"
)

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

func TestWindowsBindings(t *testing.T) {
	if !reflect.DeepEqual(localBindings, []loopback{{"127.0.0.1", "4"}, {"::1", "6"}}) {
		t.Fatal("Windows needs both loopbacks")
	}
}
