package vpncore

import (
	"fmt"
	"net"
	"os"
	"path/filepath"
	"runtime/debug"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	"github.com/metacubex/mihomo/common/observable"
	"github.com/metacubex/mihomo/component/dialer"
	"github.com/metacubex/mihomo/component/process"
	"github.com/metacubex/mihomo/component/resolver"
	"github.com/metacubex/mihomo/config"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/hub"
	"github.com/metacubex/mihomo/hub/executor"
	"github.com/metacubex/mihomo/hub/route"
	"github.com/metacubex/mihomo/listener"
	"github.com/metacubex/mihomo/listener/sing_tun"
	"github.com/metacubex/mihomo/log"
	"github.com/metacubex/mihomo/tunnel"
	"github.com/metacubex/mihomo/tunnel/statistic"
)

// TunCallback bridges Android VpnService back into Go.
// Every method returns an error so gobind clears pending Java exceptions safely.
type TunCallback interface {
	Protect(fd int32) (bool, error)
	ResolveUid(protocol int32, source, target string) (int32, error)
	ResolvePackage(uid int32) (string, error)
}

type activeTunState struct {
	callback TunCallback
	listener *sing_tun.Listener
}

const maxLogFileBytes = 5 * 1024 * 1024

var (
	coreMu         sync.Mutex
	tunMu          sync.Mutex
	dnsMu          sync.Mutex
	logMu          sync.Mutex
	installResOnce sync.Once

	socketProtection = newSocketProtector()
	sdkVersion       atomic.Int32
	coreRunning      atomic.Bool
	probeRunning     atomic.Bool
	tunRunning       atomic.Bool
	startedAtMs      atomic.Int64
	dnsSeq           atomic.Uint64

	activeTun    atomic.Pointer[activeTunState]
	tunListener  *sing_tun.Listener
	logSub       observable.Subscription[log.Event]
	logStopCh    chan struct{}
	logDoneCh    chan struct{}
)

func init() {
	route.SetEmbedMode(true)
	dialer.DefaultSocketHook = func(network, address string, conn syscall.RawConn) error {
		socketProtection.guard(conn)
		return nil
	}
}

func recoverExport(name string, out *string) {
	if r := recover(); r != nil {
		msg := fmt.Sprintf("panic in %s: %v", name, r)
		log.Errorln("[VPN] %s\n%s", msg, string(debug.Stack()))
		if out != nil && *out == "" {
			*out = msg
		}
	}
}

func installProcessResolver() {
	installResOnce.Do(func() {
		process.DefaultPackageNameResolver = func(metadata *C.Metadata) (string, error) {
			state := activeTun.Load()
			if state == nil || state.callback == nil {
				return "", process.ErrInvalidNetwork
			}
			src, dst := metadata.RawSrcAddr, metadata.RawDstAddr
			if src == nil || dst == nil {
				return "", process.ErrInvalidNetwork
			}
			if sdkVersion.Load() < 29 {
				return "", process.ErrNotFound
			}
			protocol := protocolOf(src)
			if protocol == 0 {
				return "", process.ErrInvalidNetwork
			}
			uid, err := state.callback.ResolveUid(int32(protocol), src.String(), dst.String())
			if err != nil || uid < 0 {
				return "", process.ErrNotFound
			}
			metadata.Uid = uint32(uid)
			pkg, err := state.callback.ResolvePackage(uid)
			if err != nil {
				return "", nil
			}
			return pkg, nil
		}
	})
}

func protocolOf(addr net.Addr) int {
	switch addr.Network() {
	case "tcp", "tcp4", "tcp6":
		return syscall.IPPROTO_TCP
	case "udp", "udp4", "udp6":
		return syscall.IPPROTO_UDP
	default:
		return 0
	}
}

// Init configures the mihomo home directory and Android SDK level.
func Init(homeDir string, androidSdk int32) (errMsg string) {
	defer recoverExport("Init", &errMsg)
	sdkVersion.Store(androidSdk)
	installProcessResolver()
	if strings.TrimSpace(homeDir) == "" {
		return "homeDir is empty"
	}
	if err := os.MkdirAll(homeDir, 0o755); err != nil {
		return err.Error()
	}
	C.SetHomeDir(homeDir)
	return ""
}

// CoreVersion returns the embedded mihomo version string (without leading "v").
func CoreVersion() string {
	return strings.TrimPrefix(strings.TrimSpace(C.Version), "v")
}

// IsCoreRunning reports whether the main in-process proxy core is active.
func IsCoreRunning() bool {
	return coreRunning.Load()
}

// IsProbeRunning reports whether the offline zero-TUN probe core is active.
func IsProbeRunning() bool {
	return probeRunning.Load()
}

// IsTunRunning reports whether a VpnService TUN descriptor is currently attached.
func IsTunRunning() bool {
	return tunRunning.Load()
}

// StartedAtMs returns the epoch ms when the main core was started, or 0 when stopped.
func StartedAtMs() int64 {
	return startedAtMs.Load()
}

// ValidateConfig checks a YAML configuration using mihomo's own parser without applying it.
// Returns an empty string on success, or an error description on failure.
func ValidateConfig(homeDir, yamlContent string) (errMsg string) {
	defer recoverExport("ValidateConfig", &errMsg)
	if strings.TrimSpace(homeDir) != "" {
		_ = os.MkdirAll(homeDir, 0o755)
		C.SetHomeDir(homeDir)
	}
	if strings.TrimSpace(yamlContent) == "" {
		return "configuration is empty"
	}
	if _, err := executor.ParseWithBytes([]byte(yamlContent)); err != nil {
		return err.Error()
	}
	return ""
}

// StartCore loads configPath into the embedded mihomo engine and starts the local RESTful controller.
func StartCore(homeDir, configPath, logFilePath string) (errMsg string) {
	defer recoverExport("StartCore", &errMsg)
	coreMu.Lock()
	defer coreMu.Unlock()

	if probeRunning.Load() {
		stopEngineLocked(false)
	}

	if err := os.MkdirAll(homeDir, 0o755); err != nil {
		return err.Error()
	}
	C.SetHomeDir(homeDir)
	C.SetConfig(configPath)
	if err := config.Init(homeDir); err != nil {
		return err.Error()
	}

	data, err := os.ReadFile(configPath)
	if err != nil {
		return err.Error()
	}
	if len(data) == 0 {
		return "configuration file is empty"
	}

	startLogSink(logFilePath)
	if err := hub.Parse(data); err != nil {
		stopLogSink()
		return err.Error()
	}

	probeRunning.Store(false)
	coreRunning.Store(true)
	startedAtMs.Store(time.Now().UnixMilli())
	return ""
}

// StartTun attaches an Android VpnService tun file descriptor to mihomo's sing-tun stack.
func StartTun(fd int32, callback TunCallback, stack, address, dnsCsv string, mtu int32) (ok bool) {
	defer func() {
		if r := recover(); r != nil {
			log.Errorln("[VPN] panic in StartTun: %v\n%s", r, string(debug.Stack()))
			ok = false
		}
	}()
	if fd <= 0 || callback == nil {
		return false
	}

	installProcessResolver()

	tunMu.Lock()
	defer tunMu.Unlock()

	stopTunLocked()

	state := &activeTunState{callback: callback}
	activeTun.Store(state)
	socketProtection.activate(func(sockFd int) bool {
		protected, err := callback.Protect(int32(sockFd))
		return err == nil && protected
	})

	l := startTunListener(int(fd), stack, address, dnsCsv, int(mtu))
	if l == nil {
		activeTun.CompareAndSwap(state, nil)
		socketProtection.deactivate()
		return false
	}

	state.listener = l
	tunListener = l
	tunRunning.Store(true)
	log.Infoln("[VPN] TUN attached: %v", l.Address())
	return true
}

// StopTun detaches and closes the active VpnService TUN listener.
func StopTun() {
	defer func() {
		if r := recover(); r != nil {
			log.Errorln("[VPN] panic in StopTun: %v", r)
		}
	}()
	tunMu.Lock()
	defer tunMu.Unlock()
	stopTunLocked()
}

func stopTunLocked() {
	activeTun.Store(nil)
	socketProtection.deactivate()
	if tunListener != nil {
		_ = tunListener.Close()
		tunListener = nil
	}
	tunRunning.Store(false)
}

// StopCore stops the TUN listener, local controller, inbound listeners, and active connections.
func StopCore() {
	defer func() {
		if r := recover(); r != nil {
			log.Errorln("[VPN] panic in StopCore: %v", r)
		}
	}()
	coreMu.Lock()
	defer coreMu.Unlock()
	stopEngineLocked(true)
}

// StartProbe starts a zero-TUN controller-only mihomo instance for offline latency testing.
func StartProbe(homeDir, probeConfigPath string) (errMsg string) {
	defer recoverExport("StartProbe", &errMsg)
	coreMu.Lock()
	defer coreMu.Unlock()

	if coreRunning.Load() {
		return ""
	}
	if err := os.MkdirAll(homeDir, 0o755); err != nil {
		return err.Error()
	}
	C.SetHomeDir(homeDir)
	C.SetConfig(probeConfigPath)
	if err := config.Init(homeDir); err != nil {
		return err.Error()
	}
	data, err := os.ReadFile(probeConfigPath)
	if err != nil {
		return err.Error()
	}
	if err := hub.Parse(data); err != nil {
		return err.Error()
	}
	probeRunning.Store(true)
	return ""
}

// StopProbe stops the offline latency probe instance if the main core is not running.
func StopProbe() {
	defer func() {
		if r := recover(); r != nil {
			log.Errorln("[VPN] panic in StopProbe: %v", r)
		}
	}()
	coreMu.Lock()
	defer coreMu.Unlock()
	if coreRunning.Load() || !probeRunning.Load() {
		return
	}
	stopEngineLocked(false)
}

func stopEngineLocked(stopLogs bool) {
	tunMu.Lock()
	stopTunLocked()
	tunMu.Unlock()

	closeAllConnections()
	route.ReCreateServer(&route.Config{})
	stopAllListeners()
	executor.Shutdown()

	coreRunning.Store(false)
	probeRunning.Store(false)
	startedAtMs.Store(0)

	if stopLogs {
		stopLogSink()
	}
	debug.FreeOSMemory()
}

func stopAllListeners() {
	listener.PatchInboundListeners(nil, tunnel.Tunnel, true)
	listener.ReCreateHTTP(0, tunnel.Tunnel)
	listener.ReCreateSocks(0, tunnel.Tunnel)
	listener.ReCreateRedir(0, tunnel.Tunnel)
	listener.ReCreateTProxy(0, tunnel.Tunnel)
	listener.ReCreateMixed(0, tunnel.Tunnel)
	listener.Cleanup()
}

func closeAllConnections() {
	statistic.DefaultManager.Range(func(c statistic.Tracker) bool {
		_ = c.Close()
		return true
	})
}

// UpdateSystemDns pushes the active physical network's DNS servers into mihomo and flushes DNS cache.
func UpdateSystemDns(dnsCsv string) {
	defer func() {
		if r := recover(); r != nil {
			log.Errorln("[VPN] panic in UpdateSystemDns: %v", r)
		}
	}()
	var addrs []string
	for _, raw := range strings.Split(dnsCsv, ",") {
		v := strings.TrimSpace(raw)
		if v != "" {
			addrs = append(addrs, v)
		}
	}
	seq := dnsSeq.Add(1)
	go func() {
		dnsMu.Lock()
		defer dnsMu.Unlock()
		if seq != dnsSeq.Load() {
			return
		}
		applySystemDNS(addrs)
	}()
}

// ResetNetwork closes stale outbound sockets and resets DNS resolver connections on network handoff.
func ResetNetwork() {
	defer func() {
		if r := recover(); r != nil {
			log.Errorln("[VPN] panic in ResetNetwork: %v", r)
		}
	}()
	go func() {
		closeAllConnections()
		resolver.ClearCache()
		resolver.ResetConnection()
	}()
}

// ForceGC asks Go to return unused heap memory to Android on memory pressure callbacks.
func ForceGC() {
	go func() {
		debug.FreeOSMemory()
	}()
}

func startLogSink(logFilePath string) {
	stopLogSink()
	path := strings.TrimSpace(logFilePath)
	if path == "" {
		return
	}
	_ = os.MkdirAll(filepath.Dir(path), 0o755)
	f, err := os.OpenFile(path, os.O_CREATE|os.O_WRONLY|os.O_TRUNC, 0o644)
	if err != nil {
		return
	}
	sub := log.Subscribe()
	stopCh := make(chan struct{})
	doneCh := make(chan struct{})

	logMu.Lock()
	logSub = sub
	logStopCh = stopCh
	logDoneCh = doneCh
	logMu.Unlock()

	go func() {
		defer close(doneCh)
		defer func() {
			log.UnSubscribe(sub)
			_ = f.Close()
		}()
		var written int64
		for {
			select {
			case <-stopCh:
				return
			case ev, ok := <-sub:
				if !ok {
					return
				}
				if ev.LogLevel < log.Level() {
					continue
				}
				line := fmt.Sprintf("time=\"%s\" level=%s msg=%q\n",
					time.Now().Format("15:04:05"), ev.Type(), ev.Payload)
				n, err := f.WriteString(line)
				if err == nil {
					written += int64(n)
				}
				if written >= maxLogFileBytes {
					_ = f.Close()
					_ = os.Rename(path, path+".old")
					nf, err := os.OpenFile(path, os.O_CREATE|os.O_WRONLY|os.O_TRUNC, 0o644)
					if err != nil {
						return
					}
					f = nf
					written = 0
				}
			}
		}
	}()
}

func stopLogSink() {
	logMu.Lock()
	stopCh := logStopCh
	doneCh := logDoneCh
	logSub = nil
	logStopCh = nil
	logDoneCh = nil
	logMu.Unlock()

	if stopCh != nil {
		close(stopCh)
	}
	if doneCh != nil {
		select {
		case <-doneCh:
		case <-time.After(500 * time.Millisecond):
		}
	}
}
