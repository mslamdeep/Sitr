package main

import (
	"context"
	"crypto/rand"
	"encoding/binary"
	"io"
	"net"
)

// Never resolve through the host's default DNS during a local check. A positive
// answer and SafeSearch are required so an outage cannot masquerade as filtering.
func checkResolver(ctx context.Context, udp, tcp string) bool {
	tests := []struct {
		network, address, name string
		want                   decision
	}{
		{"udp4", udp, "example.org", allowed},
		{"tcp4", tcp, "www.google.com", safeSearch},
		{"udp4", udp, "badexample.com", blocked},
	}
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	done := make(chan bool, len(tests))
	for _, test := range tests {
		go func() {
			q := domainQuestion(test.name)
			rand.Read(q[:2])
			raw, err := askLocal(ctx, test.network, test.address, q)
			if err != nil {
				done <- false
				return
			}
			value, err := inspectReply(q, raw)
			if err != nil {
				done <- false
				return
			}
			if test.want == blocked {
				// The local resolver converts positive denials into NXDOMAIN.
				done <- raw[3]&15 == 3 && word(raw[6:]) == 0
			} else {
				done <- raw[3]&15 == 0 && value == test.want
			}
		}()
	}
	for range tests {
		select {
		case <-ctx.Done():
			return false
		case ok := <-done:
			if !ok {
				return false
			}
		}
	}
	return ctx.Err() == nil
}

func askLocal(ctx context.Context, network, address string, query []byte) ([]byte, error) {
	var dial net.Dialer
	c, err := dial.DialContext(ctx, network, address)
	if err != nil {
		return nil, err
	}
	defer c.Close()
	stop := context.AfterFunc(ctx, func() { c.Close() })
	defer stop()
	if network == "udp4" {
		if _, err = c.Write(query); err != nil {
			return nil, err
		}
		response := make([]byte, 513)
		n, err := c.Read(response)
		if n > 512 {
			return nil, errDNS
		}
		return response[:n], err
	}
	var size [2]byte
	binary.BigEndian.PutUint16(size[:], uint16(len(query)))
	packet := net.Buffers{size[:], query}
	if _, err = packet.WriteTo(c); err != nil {
		return nil, err
	}
	if _, err = io.ReadFull(c, size[:]); err != nil {
		return nil, err
	}
	reply := make([]byte, word(size[:]))
	_, err = io.ReadFull(c, reply)
	return reply, err
}
