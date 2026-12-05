package transport

import (
	"bytes"
	"context"
	"crypto/sha256"
	"errors"
	"testing"
	"time"

	"github.com/libp2p/go-libp2p/core/peer"
)

func TestGitStreamRelayFetchAndErrors(t *testing.T) {
	hA, hB, _, _ := startTwoConnectedHosts(t, nil)
	ctx := context.Background()

	wantPack := []byte("PACK\x00\x00\x00\x02dummy-pack-bytes")
	wantSigRef := []byte(`{"version":1,"rid":"aaaa"}`)

	_ = NewGitStreamService(hB.Libp2pHost(), 5*time.Second, 256*1024*1024, func(
		_ context.Context,
		requester peer.ID,
		req GitPackRequest,
		sendHeader func([]byte) error,
		sendChunk func([]byte) error,
	) error {
		if requester != hA.PeerID() {
			return errors.New("unexpected requester")
		}
		if req.RID == "fail" {
			return errors.New("repo not found")
		}
		if err := sendHeader(wantSigRef); err != nil {
			return err
		}
		return sendChunk(wantPack)
	})

	clientA := NewGitStreamService(hA.Libp2pHost(), 5*time.Second, 256*1024*1024, nil)

	var gotSigRef []byte
	var gotPack bytes.Buffer
	err := clientA.FetchGitPackStream(
		ctx,
		hB.PeerID(),
		GitPackRequest{
			RID:      "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
			WantRefs: []string{"refs/heads/main"},
		},
		func(sigRef []byte) error {
			gotSigRef = append([]byte(nil), sigRef...)
			return nil
		},
		func(chunk []byte) error {
			_, werr := gotPack.Write(chunk)
			return werr
		},
	)
	if err != nil {
		t.Fatalf("FetchGitPackStream() error = %v", err)
	}
	if !bytes.Equal(gotPack.Bytes(), wantPack) || !bytes.Equal(gotSigRef, wantSigRef) {
		t.Fatalf("unexpected streamed response: pack=%q sigref=%q", gotPack.String(), string(gotSigRef))
	}

	// Remote error propagation
	if err := clientA.FetchGitPackStream(ctx, hB.PeerID(), GitPackRequest{RID: "fail"}, nil, nil); !errors.Is(err, ErrGitRemoteFailure) {
		t.Fatalf("FetchGitPackStream(fail) error = %v, want ErrGitRemoteFailure", err)
	}

	// Oversized limit enforcement
	tinyClient := NewGitStreamService(hA.Libp2pHost(), 5*time.Second, 10, nil)
	if err := tinyClient.FetchGitPackStream(ctx, hB.PeerID(), GitPackRequest{
		RID: "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
	}, nil, nil); !errors.Is(err, ErrGitStreamTooBig) {
		t.Fatalf("tiny FetchGitPackStream() error = %v, want ErrGitStreamTooBig", err)
	}
}

func TestGitStreamRelayLargeChunkedPayloadOver16MiB(t *testing.T) {
	hA, hB, _, _ := startTwoConnectedHosts(t, nil)
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()

	const totalSize = 18 * 1024 * 1024 // 18 MiB (> 16 MiB)
	const writeStep = 300 * 1024       // 300 KiB chunks
	wantSigRef := []byte(`{"version":1,"rid":"bbbb"}`)

	serverHash := sha256.New()
	_ = NewGitStreamService(hB.Libp2pHost(), 15*time.Second, 256*1024*1024, func(
		_ context.Context,
		_ peer.ID,
		_ GitPackRequest,
		sendHeader func([]byte) error,
		sendChunk func([]byte) error,
	) error {
		if err := sendHeader(wantSigRef); err != nil {
			return err
		}
		buf := make([]byte, writeStep)
		sent := 0
		for sent < totalSize {
			n := writeStep
			if sent+n > totalSize {
				n = totalSize - sent
			}
			for i := 0; i < n; i++ {
				buf[i] = byte((sent + i) % 251)
			}
			serverHash.Write(buf[:n])
			if err := sendChunk(buf[:n]); err != nil {
				return err
			}
			sent += n
		}
		return nil
	})

	clientA := NewGitStreamService(hA.Libp2pHost(), 15*time.Second, 256*1024*1024, nil)

	var gotSigRef []byte
	var gotTotal int64
	var chunkCount int
	clientHash := sha256.New()

	err := clientA.FetchGitPackStream(
		ctx,
		hB.PeerID(),
		GitPackRequest{RID: "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"},
		func(sigRef []byte) error {
			gotSigRef = append([]byte(nil), sigRef...)
			return nil
		},
		func(chunk []byte) error {
			chunkCount++
			gotTotal += int64(len(chunk))
			clientHash.Write(chunk)
			return nil
		},
	)
	if err != nil {
		t.Fatalf("FetchGitPackStream(18MiB) error = %v", err)
	}
	if !bytes.Equal(gotSigRef, wantSigRef) {
		t.Fatalf("unexpected sigref: %q", string(gotSigRef))
	}
	if gotTotal != totalSize {
		t.Fatalf("received %d bytes, want %d", gotTotal, totalSize)
	}
	if chunkCount < 2 {
		t.Fatalf("expected multi-chunk transfer, got %d chunks", chunkCount)
	}
	if !bytes.Equal(clientHash.Sum(nil), serverHash.Sum(nil)) {
		t.Fatal("SHA-256 mismatch on 18 MiB streamed payload")
	}
}
