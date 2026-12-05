package main

import (
	"bytes"
	"context"
	"encoding/base64"
	"encoding/hex"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/peerforge/p2p-node/internal/config"
	"github.com/peerforge/p2p-node/internal/identity"
	"github.com/peerforge/p2p-node/internal/transport"
)

func TestNodeCLIInitAndReload(t *testing.T) {
	keyPath := filepath.Join(t.TempDir(), "identity", "node.key")
	cfg := config.Default()
	cfg.KeyPath = keyPath

	// First run: initializes new identity and starts host
	var firstOut bytes.Buffer
	if err := run(context.Background(), cliOptions{cfg: cfg, listenOnly: true}, &firstOut); err != nil {
		t.Fatalf("first run() error = %v", err)
	}
	firstText := firstOut.String()
	for _, want := range []string{
		"PeerForge Node",
		"Initializing new peer identity...",
		"Peer ID: ",
		"Public Key: ",
		"Identity saved successfully.",
		"Node identity initialized.",
		"Listening on:",
		"/p2p/",
	} {
		if !strings.Contains(firstText, want) {
			t.Fatalf("first run output missing %q:\n%s", want, firstText)
		}
	}

	// Second run: loads existing identity with same Peer ID
	var secondOut bytes.Buffer
	if err := run(context.Background(), cliOptions{cfg: cfg, listenOnly: true}, &secondOut); err != nil {
		t.Fatalf("second run() error = %v", err)
	}
	secondText := secondOut.String()
	for _, want := range []string{
		"PeerForge Node",
		"Loading existing peer identity...",
		"Peer ID: ",
		"Node identity loaded successfully.",
		"Listening on:",
	} {
		if !strings.Contains(secondText, want) {
			t.Fatalf("second run output missing %q:\n%s", want, secondText)
		}
	}

	loaded, err := identity.Load(keyPath)
	if err != nil {
		t.Fatalf("identity.Load() error = %v", err)
	}
	if !strings.Contains(firstText, loaded.PeerID().String()) {
		t.Fatalf("first run output did not contain Peer ID %s", loaded.PeerID())
	}
	if !strings.Contains(secondText, loaded.PeerID().String()) {
		t.Fatalf("second run output did not contain Peer ID %s", loaded.PeerID())
	}

	// Ensure private key bytes from disk never appear in CLI output.
	keyBytes, err := os.ReadFile(keyPath)
	if err != nil {
		t.Fatalf("read key file: %v", err)
	}
	secrets := []string{
		base64.StdEncoding.EncodeToString(keyBytes),
		hex.EncodeToString(keyBytes),
	}
	for _, out := range []string{firstText, secondText} {
		for _, s := range secrets {
			if strings.Contains(out, s) {
				t.Fatalf("CLI output leaked private key material")
			}
		}
	}
}

func TestNodeCLIConnectAndSignedPing(t *testing.T) {
	ctx := context.Background()
	targetID, _, err := identity.LoadOrCreate(filepath.Join(t.TempDir(), "target.key"))
	if err != nil {
		t.Fatalf("LoadOrCreate(target) error = %v", err)
	}
	targetHost, err := transport.NewHost(ctx, targetID, config.Default())
	if err != nil {
		t.Fatalf("NewHost(target) error = %v", err)
	}
	defer func() { _ = targetHost.Close() }()

	cfg := config.Default()
	cfg.KeyPath = filepath.Join(t.TempDir(), "client.key")

	var out bytes.Buffer
	err = run(ctx, cliOptions{
		cfg:       cfg,
		connectTo: targetHost.FullAddrs()[0],
	}, &out)
	if err != nil {
		t.Fatalf("run(--connect) error = %v", err)
	}

	text := out.String()
	if !strings.Contains(text, "Pong verified from "+targetHost.PeerID().String()) {
		t.Fatalf("expected verified pong output, got:\n%s", text)
	}
}
