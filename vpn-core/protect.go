package vpncore

import (
	"sync"
	"syscall"
)

// socketProtector wraps VpnService.protect(fd) for mihomo's dialer.DefaultSocketHook.
//
// Sockets opened while the VPN is inactive (for example during offline speed tests or
// right across a VPN restart) are allowed to proceed and tracked in a bounded pending
// slice so that as soon as the VPN activates, every still-live socket is retroactively
// protected and cannot loop back into our own TUN.
type socketProtector struct {
	mu      sync.Mutex
	protect func(fd int) bool
	pending []syscall.RawConn
	limit   int
}

const minPendingSockets = 64

func newSocketProtector() *socketProtector {
	return &socketProtector{limit: minPendingSockets}
}

type protectResult int

const (
	socketProtected protectResult = iota
	socketRefused
	socketClosed
)

func protectSocket(conn syscall.RawConn, protect func(fd int) bool) protectResult {
	protected := false
	if err := conn.Control(func(fd uintptr) {
		protected = protect(int(fd))
	}); err != nil {
		return socketClosed
	}
	if protected {
		return socketProtected
	}
	return socketRefused
}

func (p *socketProtector) guard(conn syscall.RawConn) {
	if conn == nil {
		return
	}
	p.mu.Lock()
	protect := p.protect
	if protect == nil {
		p.holdLocked(conn)
		p.mu.Unlock()
		return
	}
	p.mu.Unlock()
	if protectSocket(conn, protect) != socketRefused {
		return
	}
	// Refused: the VPN may have restarted concurrently; re-check under lock.
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.protect == nil || protectSocket(conn, p.protect) == socketRefused {
		p.holdLocked(conn)
	}
}

func (p *socketProtector) holdLocked(conn syscall.RawConn) {
	if len(p.pending) >= p.limit {
		live := p.pending[:0]
		for _, held := range p.pending {
			if held.Control(func(uintptr) {}) == nil {
				live = append(live, held)
			}
		}
		for i := len(live); i < len(p.pending); i++ {
			p.pending[i] = nil
		}
		p.pending = live
		if next := 2 * len(live); next > minPendingSockets {
			p.limit = next
		} else {
			p.limit = minPendingSockets
		}
	}
	p.pending = append(p.pending, conn)
}

func (p *socketProtector) activate(protect func(fd int) bool) {
	p.mu.Lock()
	p.protect = protect
	pending := p.pending
	p.pending = nil
	p.limit = minPendingSockets
	p.mu.Unlock()
	for _, conn := range pending {
		p.guard(conn)
	}
}

func (p *socketProtector) deactivate() {
	p.mu.Lock()
	p.protect = nil
	p.mu.Unlock()
}
