package vpncore

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestValidateConfigRejectsEmptyAndInvalid(t *testing.T) {
	home := t.TempDir()
	if err := ValidateConfig(home, ""); err == "" {
		t.Fatal("expected error for empty yaml")
	}
	if err := ValidateConfig(home, "proxies:\n  - [broken"); err == "" {
		t.Fatal("expected error for malformed yaml")
	}
}

func TestValidateConfigAcceptsMinimalConfig(t *testing.T) {
	home := t.TempDir()
	yaml := strings.Join([]string{
		"mixed-port: 0",
		"mode: rule",
		"log-level: warning",
		"tun:",
		"  enable: false",
		"proxies: []",
		"proxy-groups: []",
		"rules:",
		"  - MATCH,DIRECT",
	}, "\n")
	if err := ValidateConfig(home, yaml); err != "" {
		t.Fatalf("expected valid config to pass, got: %s", err)
	}
}

func TestInitAndStartStopCore(t *testing.T) {
	home, err := os.MkdirTemp("", "fhclash-vpncore-test-*")
	if err != nil {
		t.Fatalf("mkdirtemp: %v", err)
	}
	defer func() { _ = os.RemoveAll(home) }()
	if err := Init(home, 34); err != "" {
		t.Fatalf("Init failed: %s", err)
	}
	cfgPath := filepath.Join(home, "config.yaml")
	logPath := filepath.Join(home, "core.log")
	yaml := strings.Join([]string{
		"mixed-port: 0",
		"mode: rule",
		"log-level: info",
		"external-controller: \"\"",
		"profile:",
		"  store-selected: false",
		"  store-fake-ip: false",
		"tun:",
		"  enable: false",
		"proxies: []",
		"proxy-groups: []",
		"rules:",
		"  - MATCH,DIRECT",
	}, "\n")
	if err := os.WriteFile(cfgPath, []byte(yaml), 0o644); err != nil {
		t.Fatalf("write config: %v", err)
	}
	if err := StartCore(home, cfgPath, logPath); err != "" {
		t.Fatalf("StartCore failed: %s", err)
	}
	if !IsCoreRunning() {
		t.Fatal("expected IsCoreRunning() == true")
	}
	if StartedAtMs() <= 0 {
		t.Fatal("expected StartedAtMs() > 0")
	}
	StopCore()
	if IsCoreRunning() {
		t.Fatal("expected IsCoreRunning() == false after StopCore")
	}
	if StartedAtMs() != 0 {
		t.Fatal("expected StartedAtMs() == 0 after StopCore")
	}
}
