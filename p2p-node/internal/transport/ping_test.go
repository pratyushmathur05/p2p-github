package transport

import (
	"bytes"
	"context"
	"crypto/rand"
	"encoding/binary"
	"errors"
	"testing"
	"time"

	"github.com/libp2p/go-libp2p/core/network"
	"github.com/libp2p/go-libp2p/p2p/security/noise"
	libp2ptls "github.com/libp2p/go-libp2p/p2p/security/tls"

	"github.com/peerforge/p2p-node/internal/config"
	"github.com/peerforge/p2p-node/internal/identity"
)

func startTwoConnectedHosts(t *testing.T, cfgMutate func(*config.Config)) (*Host, *Host, *identity.Identity, *identity.Identity) {
	t.Helper()
	ctx := context.Background()
	idA := loadTestIdentity(t, "alice")
	idB := loadTestIdentity(t, "bob")

	cfgA := config.Default()
	cfgB := config.Default()
	if cfgMutate != nil {
		cfgMutate(&cfgA)
		cfgMutate(&cfgB)
	}

	hA, err := NewHost(ctx, idA, cfgA)
	if err != nil {
		t.Fatalf("NewHost(A) error = %v", err)
	}
	hB, err := NewHost(ctx, idB, cfgB)
	if err != nil {
		_ = hA.Close()
		t.Fatalf("NewHost(B) error = %v", err)
	}

	t.Cleanup(func() {
		_ = hA.Close()
		_ = hB.Close()
	})

	connectedID, err := hA.Connect(ctx, hB.FullAddrs()[0])
	if err != nil {
		t.Fatalf("hA.Connect(hB) error = %v", err)
	}
	if connectedID != hB.PeerID() {
		t.Fatalf("connected PeerID = %s, want %s", connectedID, hB.PeerID())
	}

	return hA, hB, idA, idB
}

func TestSignedPingPongAndEncryptedTransport(t *testing.T) {
	hA, hB, _, _ := startTwoConnectedHosts(t, nil)

	res, err := hA.Ping(context.Background(), hB.PeerID())
	if err != nil {
		t.Fatalf("Ping() error = %v", err)
	}
	if res.RemotePeerID != hB.PeerID() {
		t.Fatalf("RemotePeerID = %s, want %s", res.RemotePeerID, hB.PeerID())
	}
	if res.SecurityProtocol != string(noise.ID) && res.SecurityProtocol != string(libp2ptls.ID) {
		t.Fatalf("unexpected security protocol %q (expected Noise or TLS)", res.SecurityProtocol)
	}

	// Verify no streams remain open after Ping completes.
	for _, c := range hA.Libp2pHost().Network().ConnsToPeer(hB.PeerID()) {
		if streams := c.GetStreams(); len(streams) != 0 {
			t.Fatalf("expected 0 open streams after Ping, got %d", len(streams))
		}
	}
}

func TestRejectInvalidSignatureMismatchedPeerAndBadVersions(t *testing.T) {
	hA, hB, idA, idB := startTwoConnectedHosts(t, nil)
	ctx := context.Background()

	openAndSend := func(msg PingMessage) error {
		s, err := hA.Libp2pHost().NewStream(ctx, hB.PeerID(), PingProtocolID)
		if err != nil {
			t.Fatalf("NewStream() error = %v", err)
		}
		defer func() { _ = s.Close() }()
		_ = s.SetDeadline(time.Now().Add(2 * time.Second))

		if err := writeFramedMessage(s, msg, config.DefaultMaxMessageSize); err != nil {
			return err
		}
		_ = s.CloseWrite()

		_, err = readFramedMessage(s, config.DefaultMaxMessageSize)
		return err
	}

	makeNonce := func() []byte {
		n := make([]byte, NonceSize)
		_, _ = rand.Read(n)
		return n
	}

	// 1. Invalid signature
	nonce := makeNonce()
	badSigMsg, err := hA.ping.buildSignedMessage(MsgTypePing, nonce, time.Now().Unix())
	if err != nil {
		t.Fatalf("buildSignedMessage() error = %v", err)
	}
	badSigMsg.Signature[0] ^= 0xFF
	if err := openAndSend(badSigMsg); err == nil {
		t.Fatal("expected invalid signature ping to be rejected")
	}

	// 2. Claimed sender Peer ID does not match authenticated remote peer (even if signed by idB!)
	spoofNonce := makeNonce()
	spoofMsg := PingMessage{
		Type:         MsgTypePing,
		Version:      PingProtocolVersion,
		SenderPeerID: idB.PeerID().String(),
		Nonce:        spoofNonce,
		Timestamp:    time.Now().Unix(),
	}
	payload, _ := signingPayload(spoofMsg)
	spoofMsg.Signature, _ = idA.Sign(payload)
	if err := openAndSend(spoofMsg); err == nil {
		t.Fatal("expected mismatched sender Peer ID to be rejected")
	}

	// 3. Unsupported protocol version
	verMsg := PingMessage{
		Type:         MsgTypePing,
		Version:      99,
		SenderPeerID: idA.PeerID().String(),
		Nonce:        makeNonce(),
		Timestamp:    time.Now().Unix(),
	}
	verPayload, _ := signingPayload(verMsg)
	verMsg.Signature, _ = idA.Sign(verPayload)
	if err := openAndSend(verMsg); err == nil {
		t.Fatal("expected unsupported protocol version to be rejected")
	}

	// 4. Replayed nonce
	replayMsg, err := hA.ping.buildSignedMessage(MsgTypePing, makeNonce(), time.Now().Unix())
	if err != nil {
		t.Fatalf("buildSignedMessage() error = %v", err)
	}
	if err := openAndSend(replayMsg); err != nil {
		t.Fatalf("first send of valid ping failed: %v", err)
	}
	if err := openAndSend(replayMsg); err == nil {
		t.Fatal("expected replayed ping nonce to be rejected")
	}
}

func TestRejectMalformedAndOversizedMessages(t *testing.T) {
	hA, hB, _, _ := startTwoConnectedHosts(t, func(c *config.Config) {
		c.MaxMessageSize = 512
	})
	ctx := context.Background()

	// Malformed JSON frame
	s1, err := hA.Libp2pHost().NewStream(ctx, hB.PeerID(), PingProtocolID)
	if err != nil {
		t.Fatalf("NewStream() error = %v", err)
	}
	_ = s1.SetDeadline(time.Now().Add(2 * time.Second))
	badJSON := []byte("{not valid json")
	var hdr [4]byte
	binary.BigEndian.PutUint32(hdr[:], uint32(len(badJSON)))
	_, _ = s1.Write(hdr[:])
	_, _ = s1.Write(badJSON)
	_ = s1.CloseWrite()
	if _, err := readFramedMessage(s1, 512); err == nil {
		t.Fatal("expected malformed JSON to be rejected")
	}
	_ = s1.Close()

	// Oversized frame header
	s2, err := hA.Libp2pHost().NewStream(ctx, hB.PeerID(), PingProtocolID)
	if err != nil {
		t.Fatalf("NewStream() error = %v", err)
	}
	_ = s2.SetDeadline(time.Now().Add(2 * time.Second))
	binary.BigEndian.PutUint32(hdr[:], 1024*1024)
	_, _ = s2.Write(hdr[:])
	_ = s2.CloseWrite()
	if _, err := readFramedMessage(s2, 512); err == nil {
		t.Fatal("expected oversized frame to be rejected")
	}
	_ = s2.Close()

	// Local readFramedMessage oversized check without network
	var buf bytes.Buffer
	binary.BigEndian.PutUint32(hdr[:], 1024)
	buf.Write(hdr[:])
	if _, err := readFramedMessage(&buf, 512); !errors.Is(err, ErrOversizedMessage) {
		t.Fatalf("readFramedMessage(oversized) error = %v, want ErrOversizedMessage", err)
	}
}

func TestStreamTimeoutHandled(t *testing.T) {
	ctx := context.Background()
	idA := loadTestIdentity(t, "timeout-a")
	idB := loadTestIdentity(t, "timeout-b")

	cfgA := config.Default()
	cfgA.StreamTimeout = 150 * time.Millisecond
	cfgB := config.Default()
	cfgB.StreamTimeout = 150 * time.Millisecond

	hA, err := NewHost(ctx, idA, cfgA)
	if err != nil {
		t.Fatalf("NewHost(A) error = %v", err)
	}
	defer func() { _ = hA.Close() }()

	hB, err := NewHost(ctx, idB, cfgB)
	if err != nil {
		t.Fatalf("NewHost(B) error = %v", err)
	}
	defer func() { _ = hB.Close() }()

	// Replace hB's handler with a stalling handler that reads nothing and never responds.
	hB.Libp2pHost().SetStreamHandler(PingProtocolID, func(s network.Stream) {
		time.Sleep(500 * time.Millisecond)
		_ = s.Close()
	})

	if _, err := hA.Connect(ctx, hB.FullAddrs()[0]); err != nil {
		t.Fatalf("Connect() error = %v", err)
	}

	if _, err := hA.Ping(ctx, hB.PeerID()); err == nil {
		t.Fatal("expected Ping to fail with stream timeout")
	}
}
