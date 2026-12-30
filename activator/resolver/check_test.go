//go:build windows || linux

package main

import (
	"context"
	"testing"
	"time"
)

func TestResolverCheckBothTransports(t *testing.T) {
	// No host resolver, provider or system setting participates in these checks.
	for _, mode := range []string{"ok", "outage", "unsafe", "allowed", "bad-id", "refused", "timeout"} {
		t.Run(mode, func(t *testing.T) {
			lookup := func(ctx context.Context, request []byte) ([]byte, error) {
				q, err := parseQuery(request)
				if err != nil {
					return nil, err
				}
				if mode == "outage" {
					return denied(request, q.end), nil
				}
				if mode == "timeout" {
					<-ctx.Done()
					return nil, ctx.Err()
				}
				switch q.name {
				case "www.google.com":
					if mode != "unsafe" {
						return sampleReply(request, sampleIP(216, 239, 38, 120)), nil
					}
				case "badexample.com":
					if mode == "refused" {
						return nil, errDNS
					}
					if mode != "allowed" {
						return denied(request, q.end), nil
					}
				case "example.org":
				default:
					return nil, errDNS
				}
				raw := sampleReply(request, sampleIP(93, 184, 216, 34))
				if mode == "bad-id" {
					raw[0] ^= 1
				}
				return raw, nil
			}
			s, err := localStart("0", lookup)
			if err != nil {
				t.Fatal(err)
			}
			defer s.close()
			budget := 3 * time.Second
			if mode == "timeout" {
				budget = 80 * time.Millisecond
			}
			ctx, cancel := context.WithTimeout(t.Context(), budget)
			defer cancel()
			ok := checkResolver(ctx, s.udp[0].LocalAddr().String(), s.tcp[0].Addr().String())
			if ok != (mode == "ok") {
				t.Fatalf("unexpected result %v", ok)
			}
			if mode == "timeout" && ctx.Err() == nil {
				t.Fatal("expected timeout")
			}
		})
	}
}
