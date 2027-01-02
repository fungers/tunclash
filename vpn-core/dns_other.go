//go:build !android || !cmfa

package vpncore

import (
	"github.com/metacubex/mihomo/component/resolver"
)

func applySystemDNS(_ []string) {
	resolver.ClearCache()
	resolver.ResetConnection()
}
