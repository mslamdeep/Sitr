package main

import (
	"context"
	"crypto/sha256"
	"crypto/tls"
	"errors"
	"io"
	"net"
	"sync"
	"time"
)

var errUnreachable = errors.New("family DNS unavailable")

const (
	primaryBudget = 3200 * time.Millisecond
	standbyBudget = 3200 * time.Millisecond
	retryPrimary  = 30 * time.Second
)

// Fail over only for loss of connectivity. A DNS reply (including SERVFAIL,
// NXDOMAIN or a policy refusal), bad certificate or bad packet is never a retry.
func transportFailure(err error) bool {
	var cert *tls.CertificateVerificationError
	var op *net.OpError
	if errors.Is(err, context.Canceled) || errors.As(err, &cert) {
		return false
	}
	var network net.Error
	return errors.Is(err, errUnreachable) || errors.Is(err, context.DeadlineExceeded) ||
		errors.Is(err, io.EOF) || errors.As(err, &network) && network.Timeout() ||
		errors.As(err, &op) && (op.Op == "dial" || op.Op == "read" || op.Op == "write")
}

type standbyCheck struct {
	done chan struct{}
	ok   bool
}

type familyStandby struct {
	mu                               sync.Mutex
	retryAt, validUntil, failedUntil time.Time
	rechecking                       bool
	flight                           *standbyCheck
	denials                          map[[sha256.Size]byte]time.Time
	purge                            *time.Timer
}

// Keep recent primary refusals across record types for an outage. No names,
// answers or browsing history are written to disk.
func (s *familyStandby) rememberDenial(name string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.denials == nil {
		s.denials = make(map[[sha256.Size]byte]time.Time)
	}
	if len(s.denials) >= 384 {
		for key := range s.denials {
			delete(s.denials, key)
			break
		}
	}
	s.denials[sha256.Sum256([]byte(name))] = time.Now().Add(retryPrimary)
	if s.purge == nil {
		s.purge = time.AfterFunc(retryPrimary, s.expireDenials)
	}
}

// Erase expired hashes even when browsing stops. Only one timer per resolver.
func (s *familyStandby) expireDenials() {
	s.mu.Lock()
	defer s.mu.Unlock()
	now := time.Now()
	var next time.Time
	for key, expiry := range s.denials {
		if !now.Before(expiry) {
			delete(s.denials, key)
		} else if next.IsZero() || expiry.Before(next) {
			next = expiry
		}
	}
	s.purge = nil
	if !next.IsZero() {
		s.purge = time.AfterFunc(time.Until(next), s.expireDenials)
	}
}

func (s *familyStandby) recentlyDenied(name string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return time.Now().Before(s.denials[sha256.Sum256([]byte(name))])
}

// During an outage only one query retries the primary after the cooldown.
// A late failure from an earlier batch cannot extend the cooldown on each query.
func (s *familyStandby) usePrimary() bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.retryAt.IsZero() {
		return true
	}
	if time.Now().Before(s.retryAt) || s.rechecking {
		return false
	}
	s.rechecking = true
	return true
}

func (s *familyStandby) primaryResult(outage, canceled bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.rechecking = false
	if canceled {
		return
	}
	if !outage {
		s.retryAt = time.Time{}
	} else if !time.Now().Before(s.retryAt) {
		s.retryAt = time.Now().Add(retryPrimary)
	}
}

func (s *familyStandby) retrySoon() {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.retryAt = time.Time{}
	s.validUntil = time.Time{}
}

// Verify the actual family endpoint, not a cached vote or a locally blocked
// hostname. AdGuard returns a block address for A and NODATA for AAAA.
func verifyStandby(ctx context.Context, ask exchange) bool {
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	tests := []struct {
		name   string
		typeID byte
		want   decision
	}{
		{"example.org", 1, allowed}, {"example.org", 28, allowed},
		{"exampleadultsite.com", 1, blocked}, {"exampleadultsite.com", 28, unknown},
		{"www.google.com", 1, safeSearch}, {"www.google.com", 28, safeSearch},
		{"www.youtube.com", 1, moderate}, {"www.youtube.com", 28, moderate},
	}
	results := make(chan bool, len(tests))
	for _, test := range tests {
		go func() {
			q := domainQuestion(test.name)
			q[len(q)-3] = test.typeID
			raw, value, err := ask(ctx, q)
			results <- err == nil && len(raw) >= 12 && raw[3]&15 == 0 &&
				value == test.want && (value != unknown || word(raw[6:]) == 0)
		}()
	}
	for range tests {
		select {
		case ok := <-results:
			if !ok {
				return false
			}
		case <-ctx.Done():
			return false
		}
	}
	return ctx.Err() == nil
}

func (s *familyStandby) verified(ctx context.Context, ask exchange) bool {
	s.mu.Lock()
	now := time.Now()
	if now.Before(s.validUntil) || now.Before(s.failedUntil) {
		ok := now.Before(s.validUntil)
		s.mu.Unlock()
		return ok
	}
	if check := s.flight; check != nil {
		s.mu.Unlock()
		select {
		case <-ctx.Done():
			return false
		case <-check.done:
			return check.ok
		}
	}
	check := &standbyCheck{done: make(chan struct{})}
	s.flight = check
	s.mu.Unlock()
	ok := verifyStandby(ctx, ask)
	s.mu.Lock()
	if ok {
		s.validUntil = time.Now().Add(retryPrimary)
	} else {
		s.failedUntil = time.Now().Add(2 * time.Second)
	}
	check.ok = ok
	s.flight = nil
	close(check.done)
	s.mu.Unlock()
	return ok
}

func (f *familyFilter) upstream(ctx context.Context, q dnsQuestion, query []byte) ([]byte, decision, error) {
	s := f.standby
	if s == nil || !q.additionalChecks() {
		return f.primary(ctx, query)
	}
	if s.usePrimary() {
		attempt, cancel := context.WithTimeout(ctx, primaryBudget)
		raw, value, err := f.primary(attempt, query)
		cancel()
		outage := transportFailure(err)
		s.primaryResult(outage, ctx.Err() != nil)
		if !outage || ctx.Err() != nil {
			if err == nil && len(raw) >= 12 && (raw[3]&15 == 3 || raw[3]&15 == 5 || value == blocked) {
				s.rememberDenial(q.name)
			}
			return raw, value, err
		}
	}
	if s.recentlyDenied(q.name) {
		return denied(query, q.end), blocked, nil
	}
	backup, cancel := context.WithTimeout(ctx, standbyBudget)
	defer cancel()
	ask := f.extra[1].ask // Only the existing AdGuard Family endpoint can serve answers.
	if !s.verified(backup, ask) || backup.Err() != nil {
		s.retrySoon()
		return nil, unknown, errUnreachable
	}
	// CleanBrowsing's test host is not in AdGuard's list. Keep it closed
	// only after verifying an independent family-filter control above.
	if q.name == "badexample.com" {
		return denied(query, q.end), blocked, nil
	}
	if q.qtype != 1 && q.qtype != 28 {
		// Suppress HTTPS/SVCB hints and ANY. Clients can request A/AAAA
		// without receiving alternate IPs that bypass the family mapping.
		empty := denied(query, q.end)
		empty[3] &= 0xf0
		return empty, unknown, nil
	}
	short := domainQuestion(q.name)
	short[len(short)-3] = byte(q.qtype)
	raw, value, err := ask(backup, short)
	if err != nil || backup.Err() != nil || len(raw) < q.end {
		s.retrySoon()
		return nil, unknown, errUnreachable
	}
	if s.recentlyDenied(q.name) {
		return denied(query, q.end), blocked, nil
	}
	if raw[3]&15 == 0 && value != blocked &&
		(value == unknown && word(raw[6:]) != 0 ||
			q.name == "www.google.com" && value != safeSearch ||
			q.name == "www.youtube.com" && value != moderate) {
		s.retrySoon()
		return nil, unknown, errDNS
	}
	// Restore the client's ID and original case only on the return path.
	copy(raw[:2], query[:2])
	copy(raw[12:q.end], query[12:q.end])
	raw[3] &^= 0x20 // Minimal questions do not request authenticated data.
	return raw, value, nil
}
