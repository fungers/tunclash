//go:build android

package vpncore

import (
	"net"
	"net/netip"
	"strings"
	"syscall"

	"github.com/metacubex/mihomo/constant"
	LC "github.com/metacubex/mihomo/listener/config"
	"github.com/metacubex/mihomo/listener/sing_tun"
	"github.com/metacubex/mihomo/log"
	"github.com/metacubex/mihomo/tunnel"
)

// startTunListener takes ownership of fd, duplicates it for sing_tun.New, and closes the original.
// Modeled directly after FlClash v0.9.5 core/tun/tun.go so descriptor ownership is always deterministic.
func startTunListener(fd int, stack, address, dnsCsv string, mtu int) *sing_tun.Listener {
	if fd <= 0 {
		log.Errorln("[VPN-TUN] invalid fd: %d", fd)
		return nil
	}

	tunStack, ok := constant.StackTypeMapping[strings.ToLower(strings.TrimSpace(stack))]
	if !ok {
		tunStack = constant.TunGvisor
	}

	var prefix4 []netip.Prefix
	var prefix6 []netip.Prefix
	for _, item := range strings.Split(address, ",") {
		a := strings.TrimSpace(item)
		if a == "" {
			continue
		}
		prefix, err := netip.ParsePrefix(a)
		if err != nil {
			log.Errorln("[VPN-TUN] parse address %q: %v", a, err)
			_ = syscall.Close(fd)
			return nil
		}
		if prefix.Addr().Is4() {
			prefix4 = append(prefix4, prefix)
		} else {
			prefix6 = append(prefix6, prefix)
		}
	}

	var dnsHijack []string
	for _, item := range strings.Split(dnsCsv, ",") {
		d := strings.TrimSpace(item)
		if d == "" {
			continue
		}
		hijack := d
		if !strings.Contains(d, ":") || (strings.Count(d, ":") > 1 && !strings.HasPrefix(d, "[")) {
			hijack = net.JoinHostPort(d, "53")
		}
		if _, err := netip.ParseAddrPort(hijack); err != nil {
			log.Errorln("[VPN-TUN] parse dns-hijack %q: %v", hijack, err)
			_ = syscall.Close(fd)
			return nil
		}
		dnsHijack = append(dnsHijack, hijack)
	}

	dupFd, err := syscall.Dup(fd)
	if err != nil {
		log.Errorln("[VPN-TUN] dup fd: %v", err)
		_ = syscall.Close(fd)
		return nil
	}
	defer func() { _ = syscall.Close(fd) }()

	if mtu <= 0 {
		mtu = 9000
	}

	options := LC.Tun{
		Enable:              true,
		Device:              "FhClash",
		Stack:               tunStack,
		DNSHijack:           dnsHijack,
		AutoRoute:           false,
		AutoDetectInterface: false,
		Inet4Address:        prefix4,
		Inet6Address:        prefix6,
		MTU:                 uint32(mtu),
		FileDescriptor:      dupFd,
	}

	listener, err := sing_tun.New(options, tunnel.Tunnel)
	if err != nil {
		log.Errorln("[VPN-TUN] sing_tun.New failed: %v", err)
		return nil
	}
	return listener
}
