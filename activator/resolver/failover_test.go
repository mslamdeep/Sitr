//go:build windows || linux

package main

import (
	"bytes"
	"context"
	"crypto/tls"
	"errors"
	"net/netip"
	"os"
	"sync"
	"sync/atomic"
	"testing"
	"testing/synctest"
	"time"
)

func disconnected(context.Context, []byte) ([]byte, decision, error) {
	return nil, unknown, errUnreachable
}

func familyFixture(t *testing.T, primary, cloud, backup exchange) *familyFilter {
	t.Helper()
	f := fakeFilter(primary, cloud, backup)
	f.standby = &familyStandby{}
	return f
}

func familyAnswer(_ context.Context, q []byte) ([]byte, decision, error) {
	question, err := parseQuery(q)
	if err != nil || word(q) != 0 || question.end != len(q) || q[3] != 0 {
		return nil, unknown, errDNS
	}
	addr := [2]string{"93.184.216.34", "2606:4700::1111"}
	switch question.name {
	case "www.google.com":
		addr = [2]string{"216.239.38.120", "2001:4860:4802:32::78"}
	case "www.youtube.com":
		addr = [2]string{"216.239.38.119", "2001:4860:4802:32::77"}
	case "exampleadultsite.com":
		if question.qtype == 28 {
			return sampleReply(q), unknown, nil
		}
		addr[0] = "94.140.14.35"
	}
	i := 0
	if question.qtype == 28 {
		i = 1
	} else if question.qtype != 1 {
		return nil, unknown, errDNS
	}
	ip := netip.MustParseAddr(addr[i]).AsSlice()
	raw := sampleReply(q, resource([]byte{192, 12}, byte(question.qtype), ip...))
	v, err := inspectReply(q, raw)
	return raw, v, err
}

func TestStandbyTimeoutReturnAndPrivacy(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		var calls int
		f := familyFixture(t, func(ctx context.Context, q []byte) ([]byte, decision, error) {
			calls++
			if calls == 1 {
				<-ctx.Done()
				return nil, unknown, ctx.Err()
			}
			return sampleReply(q), unknown, nil
		}, fixed(allowed), familyAnswer)
		server := localServer{ctx: t.Context(), lookup: f.resolve}
		q := domainQuestion("WwW.Google.COM")
		q[0], q[1], q[len(q)-3] = 23, 39, 28
		question := sampleOPT(q)
		start := time.Now()
		for i := 0; i < 2; i++ {
			reply := server.answer(question, false)
			if v, err := inspectReply(q, reply); err != nil || v != safeSearch ||
				!bytes.Equal(reply[12:len(q)], q[12:]) || calls != 1 {
				t.Fatalf("wrong fallback case, ID, type or mapping: %v %v calls=%d", v, err, calls)
			}
		}
		if time.Since(start) != primaryBudget {
			t.Fatal("unresponsive primary consumed the standby budget")
		}
		time.Sleep(retryPrimary)
		if reply := server.answer(question, true); !bytes.Equal(reply, sampleReply(q)) || calls != 2 {
			t.Fatal("primary did not resume")
		}
	})
}

func TestStandbyNeverRetriesPolicyOrValidation(t *testing.T) {
	for _, err := range []error{errDNS, context.Canceled, &tls.CertificateVerificationError{Err: errors.New("certificate")}} {
		f := familyFixture(t, func(context.Context, []byte) ([]byte, decision, error) {
			return nil, unknown, err
		}, fixed(allowed), familyAnswer)
		if _, got := f.resolve(t.Context(), domainQuestion("example.org")); got != err {
			t.Errorf("swallowed %v", err)
		}
	}
	for _, rcode := range []byte{0, 2, 3, 5} {
		q := domainQuestion("sample.example.org")
		raw := sampleReply(q)
		raw[3] |= rcode
		f := familyFixture(t, func(context.Context, []byte) ([]byte, decision, error) {
			return raw, unknown, nil
		}, fixed(allowed), familyAnswer)
		if got, err := f.resolve(t.Context(), q); err != nil || !bytes.Equal(got, raw) {
			t.Fatalf("substituted response for rcode %d", rcode)
		}
		if rcode == 3 || rcode == 5 {
			f.primary = disconnected
			q[len(q)-3] = 28
			if got, err := f.resolve(t.Context(), q); err != nil || !bytes.Equal(got, denied(q, len(q))) {
				t.Fatal("lost refusal across record types")
			}
		}
	}
}

func TestStandbyFailsClosed(t *testing.T) {
	for _, name := range []string{"example.org", "www.google.com", "www.youtube.com", "exampleadultsite.com"} {
		f := familyFixture(t, disconnected, fixed(allowed), func(ctx context.Context, q []byte) ([]byte, decision, error) {
			if question, _ := parseQuery(q); question.name == name {
				return nil, unknown, errDNS
			}
			return familyAnswer(ctx, q)
		})
		q := domainQuestion("good.example.org")
		server := localServer{ctx: t.Context(), lookup: f.resolve}
		if got := server.answer(q, true); !bytes.Equal(got, localShort(q, len(q), false)) {
			t.Fatalf("unqualified backup accepted without %s", name)
		}
		f.primary = fixed(allowed)
		if _, err := f.resolve(t.Context(), q); err != nil {
			t.Fatal("dual outage prevented immediate primary retry")
		}
	}
	f := familyFixture(t, disconnected, fixed(blocked), familyAnswer)
	if result, err := f.resolve(t.Context(), domainQuestion("good.example.org")); err != nil || result[3]&15 != 3 {
		t.Fatal("ignored independent veto")
	}
}

func TestStandbyScopeAndHints(t *testing.T) {
	var requests atomic.Int32
	f := familyFixture(t, disconnected, fixed(allowed), func(ctx context.Context, q []byte) ([]byte, decision, error) {
		requests.Add(1)
		return familyAnswer(ctx, q)
	})
	txt := domainQuestion("example.org")
	txt[len(txt)-3] = 16
	for _, q := range [][]byte{domainQuestion("printer.local"), domainQuestion("router"), txt} {
		if _, err := f.resolve(t.Context(), q); err == nil || requests.Load() != 0 {
			t.Fatal("private or unsupported lookup sent to standby")
		}
	}
	if result, err := f.resolve(t.Context(), domainQuestion("nude.example.org")); err != nil || result[3]&15 != 3 || requests.Load() != 0 {
		t.Fatal("missed local policy")
	}
	for _, kind := range []byte{64, 65, 255} {
		q := domainQuestion("www.google.com")
		q[len(q)-3] = kind
		if got, err := f.resolve(t.Context(), q); err != nil || !bytes.Equal(got, sampleReply(q)) {
			t.Fatalf("unsafe hints for type %d", kind)
		}
	}
}

func TestStandbyRejectsChangedMapping(t *testing.T) {
	var drift atomic.Bool
	f := familyFixture(t, disconnected, fixed(allowed), func(ctx context.Context, q []byte) ([]byte, decision, error) {
		if drift.Load() && bytes.Equal(q, domainQuestion("www.google.com")) {
			return sampleReply(q, sampleIP(93, 184, 216, 34)), allowed, nil
		}
		return familyAnswer(ctx, q)
	})
	if _, err := f.resolve(t.Context(), domainQuestion("example.org")); err != nil {
		t.Fatal(err)
	}
	drift.Store(true)
	if _, err := f.resolve(t.Context(), domainQuestion("www.google.com")); err == nil {
		t.Fatal("an earlier probe authorized an unsafe mapping")
	}
	if _, err := f.resolve(t.Context(), domainQuestion("example.org")); err == nil {
		t.Fatal("failed control did not invalidate qualification")
	}
}

func TestStandbyCancellationAndExpiry(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		q := domainQuestion("sample.example.org")
		f := familyFixture(t, func(ctx context.Context, _ []byte) ([]byte, decision, error) {
			<-ctx.Done()
			return nil, unknown, ctx.Err()
		}, fixed(allowed), familyAnswer)
		short, cancel := context.WithTimeout(t.Context(), time.Second)
		defer cancel()
		if _, err := f.resolve(short, q); !errors.Is(err, context.DeadlineExceeded) {
			t.Fatal("parent cancellation started a fallback")
		}
		f.primary = func(_ context.Context, q []byte) ([]byte, decision, error) {
			return denied(q, len(q)), blocked, nil
		}
		if result, err := f.resolve(t.Context(), q); err != nil || result[3]&15 != 3 {
			t.Fatal("cancellation disabled the primary")
		}
		time.Sleep(31 * time.Second)
		f.standby.mu.Lock()
		expired := len(f.standby.denials) == 0 && f.standby.purge == nil
		f.standby.mu.Unlock()
		if !expired {
			t.Fatal("stale primary denial survived while idle")
		}
		f.primary = disconnected
		if result, err := f.resolve(t.Context(), q); err != nil || result[3]&15 != 0 {
			t.Fatal("expired denial retained")
		}
	})
}

func TestStandbyConcurrentQualification(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		var controls atomic.Int32
		wait := make(chan struct{})
		f := familyFixture(t, disconnected, fixed(allowed), func(ctx context.Context, q []byte) ([]byte, decision, error) {
			if question, _ := parseQuery(q); question.name != "batch.example.org" {
				controls.Add(1)
				<-wait
			}
			return familyAnswer(ctx, q)
		})
		var group sync.WaitGroup
		for i := range 64 {
			group.Go(func() {
				q := domainQuestion("batch.example.org")
				q[1] = byte(i + 1)
				r, err := f.resolve(t.Context(), q)
				if err != nil || word(r) != word(q) {
					t.Error("wrong reply on concurrent fallback")
				}
			})
		}
		synctest.Wait()
		close(wait)
		group.Wait()
		if controls.Load() != 8 {
			t.Fatalf("duplicate controls, got %d", controls.Load())
		}
		time.Sleep(retryPrimary)
		if _, err := f.resolve(t.Context(), domainQuestion("batch.example.org")); err != nil || controls.Load() != 16 {
			t.Fatal("did not requalify after expiry")
		}
	})
}

func TestStandbyLive(t *testing.T) {
	if os.Getenv("SITR_LIVE_DOH") != "1" {
		t.Skip("optional live family DNS check with simulated primary outage")
	}
	f := familyFixture(t, disconnected, families.extra[0].ask, families.extra[1].ask)
	server, err := localStart("0", f.resolve)
	if err != nil {
		t.Fatal(err)
	}
	defer server.close()
	ctx, cancel := context.WithTimeout(t.Context(), 15*time.Second)
	defer cancel()
	udp := server.udp[0].LocalAddr().String()
	tcp := server.tcp[0].Addr().String()
	if !checkResolver(ctx, udp, tcp) {
		t.Fatal("loopback family check failed during outage")
	}
	for _, test := range []struct {
		name string
		want decision
	}{
		{"example.org", allowed}, {"www.google.com", safeSearch},
		{"www.youtube.com", moderate}, {"exampleadultsite.com", blocked}, {"nudity.testcategory.com", blocked},
	} {
		for _, kind := range []byte{1, 28} {
			q := domainQuestion(test.name)
			q[0], q[1], q[len(q)-3] = 13, 33, kind
			r, err := askLocal(ctx, "udp4", udp, q)
			if err != nil {
				t.Fatal(err)
			}
			v, err := inspectReply(q, r)
			if err != nil || (test.want == blocked && r[3]&15 != 3) || (test.want != blocked && v != test.want) {
				t.Fatalf("%s/%d returned verdict %v, rcode %d, %v", test.name, kind, v, r[3]&15, err)
			}
		}
	}
}
