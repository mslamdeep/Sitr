//go:build windows || linux

package main

import (
	"bytes"
	"context"
	"strconv"
	"sync"
	"sync/atomic"
	"testing"
	"testing/synctest"
	"time"
)

// Synthetic providers and a virtual clock exercise real cancellation and cache
// expiry without contacting a resolver or adding wall-clock delays to CI.
func TestPrimaryTimeoutAndRecovery(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		query := domainQuestion("primary.example.org")
		query[0], query[1] = 0x45, 0x98
		unresponsive := func(ctx context.Context, _ []byte) ([]byte, decision, error) {
			<-ctx.Done()
			return nil, unknown, ctx.Err()
		}
		f := fakeFilter(unresponsive, fixed(allowed), fixed(allowed))
		s := localServer{ctx: t.Context(), lookup: f.resolve}
		start := time.Now()
		if got := s.answer(query, true); !bytes.Equal(got, localShort(query, len(query), false)) {
			t.Fatal("missing primary must yield SERVFAIL, never a supplemental answer")
		}
		if elapsed := time.Since(start); elapsed != 7*time.Second {
			t.Fatalf("unexpected listener deadline: %v", elapsed)
		}
		f.primary = fixed(safeSearch)
		if got := s.answer(query, false); !bytes.Equal(got, sampleReply(query)) {
			t.Fatal("primary did not recover on the next query")
		}
	})
}

func TestSupplementalTimeoutRecoveryAndExpiry(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		query := domainQuestion("supplemental.example.org")
		primary := sampleReply(query, sampleIP(192, 0, 2, 1))
		var calls atomic.Int32
		secondary := func(ctx context.Context, _ []byte) ([]byte, decision, error) {
			switch calls.Add(1) {
			case 1:
				<-ctx.Done()
				return nil, blocked, ctx.Err()
			case 2:
				return nil, blocked, nil
			default:
				return nil, allowed, nil
			}
		}
		f := fakeFilter(func(context.Context, []byte) ([]byte, decision, error) {
			return primary, safeSearch, nil
		}, secondary, fixed(allowed))
		check := func(want []byte, count int32) {
			t.Helper()
			got, err := f.resolve(t.Context(), query)
			if err != nil || !bytes.Equal(got, want) || calls.Load() != count {
				t.Fatalf("wrong result or retry count: %v, %d calls, want %d", err, calls.Load(), count)
			}
		}
		start := time.Now()
		check(primary, 1)
		if elapsed := time.Since(start); elapsed != secondaryBudget {
			t.Fatalf("secondary blocked primary for %v", elapsed)
		}
		check(denied(query, len(query)), 2)
		time.Sleep(29 * time.Second)
		check(denied(query, len(query)), 2)
		time.Sleep(time.Second)
		check(primary, 3)
	})
}

func TestSimultaneousQueriesKeepIndependentReplies(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		release := make(chan struct{})
		var calls atomic.Int32
		secondary := func(ctx context.Context, query []byte) ([]byte, decision, error) {
			if !bytes.Equal(query, domainQuestion("batch.example.org")) {
				t.Error("supplemental lookup received client-specific details")
			}
			calls.Add(1)
			select {
			case <-release:
				return nil, allowed, nil
			case <-ctx.Done():
				return nil, unknown, ctx.Err()
			}
		}
		f := fakeFilter(fixed(allowed), secondary, secondary)
		var group sync.WaitGroup
		for i := range 96 {
			group.Go(func() {
				q := domainQuestion("batch.example.org")
				q[1], q[len(q)-3] = byte(i+1), []byte{1, 28, 64, 65}[i%4]
				reply, err := f.resolve(t.Context(), q)
				if err != nil || !bytes.Equal(reply, sampleReply(q)) {
					t.Errorf("request %d lost its ID or record type", i)
				}
			})
		}
		synctest.Wait()
		close(release)
		group.Wait()
		if calls.Load() != 2 {
			t.Fatalf("expected one lookup per secondary, got %d", calls.Load())
		}
	})
}

func BenchmarkSyntheticResolver(b *testing.B) {
	for _, names := range []int{1, 1024} {
		b.Run(strconv.Itoa(names)+"-names", func(b *testing.B) {
			queries := make([][]byte, names)
			for i := range queries {
				queries[i] = domainQuestion(strconv.Itoa(i) + ".example.org")
			}
			f := fakeFilter(fixed(allowed), fixed(allowed), fixed(allowed))
			b.ReportAllocs()
			b.ResetTimer()
			b.RunParallel(func(pb *testing.PB) {
				i := 0
				for pb.Next() {
					if _, err := f.resolve(b.Context(), queries[i%names]); err != nil {
						b.Error(err)
					}
					i++
				}
			})
		})
	}
}
