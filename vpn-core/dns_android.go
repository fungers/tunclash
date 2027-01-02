//go:build android && cmfa

package vpncore

import (
	"github.com/metacubex/mihomo/dns"
)

func applySystemDNS(addrs []string) {
	dns.UpdateSystemDNS(addrs)
	dns.FlushCacheWithDefaultResolver()
}
