package vpncore

import (
	"errors"
	"testing"
)

type fakeRawConn struct {
	fd     uintptr
	closed bool
}

func (f *fakeRawConn) Control(fn func(fd uintptr)) error {
	if f.closed {
		return errors.New("closed")
	}
	fn(f.fd)
	return nil
}

func (f *fakeRawConn) Read(func(fd uintptr) bool) error  { return nil }
func (f *fakeRawConn) Write(func(fd uintptr) bool) error { return nil }

func TestSocketProtectorPendingActivatedLater(t *testing.T) {
	p := newSocketProtector()
	c1 := &fakeRawConn{fd: 11}
	c2 := &fakeRawConn{fd: 22, closed: true}

	// While inactive, sockets are held without blocking.
	p.guard(c1)
	p.guard(c2)

	var protected []int
	p.activate(func(fd int) bool {
		protected = append(protected, fd)
		return true
	})

	if len(protected) != 1 || protected[0] != 11 {
		t.Fatalf("expected fd 11 protected on activate, got %v", protected)
	}

	c3 := &fakeRawConn{fd: 33}
	p.guard(c3)
	if len(protected) != 2 || protected[1] != 33 {
		t.Fatalf("expected fd 33 protected immediately, got %v", protected)
	}
}

func TestSocketProtectorRequeuesRefusedSocket(t *testing.T) {
	p := newSocketProtector()
	allow := false
	var protected []int

	p.activate(func(fd int) bool {
		if !allow {
			return false
		}
		protected = append(protected, fd)
		return true
	})

	c := &fakeRawConn{fd: 44}
	p.guard(c)
	if len(protected) != 0 {
		t.Fatalf("expected refused socket not recorded, got %v", protected)
	}

	allow = true
	p.activate(func(fd int) bool {
		protected = append(protected, fd)
		return true
	})

	if len(protected) != 1 || protected[0] != 44 {
		t.Fatalf("expected queued fd 44 protected after reactivation, got %v", protected)
	}

	p.deactivate()
	c5 := &fakeRawConn{fd: 55}
	p.guard(c5)
	if len(protected) != 1 {
		t.Fatalf("expected no protect calls after deactivate, got %v", protected)
	}
}
