//go:build !android

package vpncore

import "github.com/metacubex/mihomo/listener/sing_tun"

func startTunListener(_ int, _, _, _ string, _ int) *sing_tun.Listener {
	return nil
}
