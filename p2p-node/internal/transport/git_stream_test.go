package transport

import (
	"context"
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

	_ = NewGitStreamService(hB.Libp2pHost(), 5*time.Second, 1024*1024, func(_ context.Context, requester peer.ID, req GitPackRequest) (GitPackResponse, error) {
		if requester != hA.PeerID() {
			return GitPackResponse{}, errors.New("unexpected requester")
		}
		if req.RID == "fail" {
			return GitPackResponse{}, errors.New("repo not found")
		}
		return GitPackResponse{
			Packfile:   wantPack,
			SigRefJSON: wantSigRef,
		}, nil
	})

	clientA := NewGitStreamService(hA.Libp2pHost(), 5*time.Second, 1024*1024, nil)

	resp, err := clientA.FetchGitPack(ctx, hB.PeerID(), GitPackRequest{
		RID:      "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
		WantRefs: []string{"refs/heads/main"},
	})
	if err != nil {
		t.Fatalf("FetchGitPack() error = %v", err)
	}
	if string(resp.Packfile) != string(wantPack) || string(resp.SigRefJSON) != string(wantSigRef) {
		t.Fatalf("unexpected GitPackResponse: %+v", resp)
	}

	// Remote error propagation
	if _, err := clientA.FetchGitPack(ctx, hB.PeerID(), GitPackRequest{RID: "fail"}); !errors.Is(err, ErrGitRemoteFailure) {
		t.Fatalf("FetchGitPack(fail) error = %v, want ErrGitRemoteFailure", err)
	}

	// Oversized limit enforcement
	tinyClient := NewGitStreamService(hA.Libp2pHost(), 5*time.Second, 10, nil)
	if _, err := tinyClient.FetchGitPack(ctx, hB.PeerID(), GitPackRequest{
		RID: "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
	}); !errors.Is(err, ErrGitStreamTooBig) {
		t.Fatalf("tiny FetchGitPack() error = %v, want ErrGitStreamTooBig", err)
	}
}
