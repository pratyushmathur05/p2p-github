package grpcserver

import (
	"bytes"
	"context"
	"errors"
	"io"
	"path/filepath"
	"testing"
	"time"

	"github.com/libp2p/go-libp2p/core/peer"
	"google.golang.org/grpc"
	"google.golang.org/grpc/credentials/insecure"

	"github.com/peerforge/p2p-node/internal/config"
	"github.com/peerforge/p2p-node/internal/discovery"
	"github.com/peerforge/p2p-node/internal/identity"
	pb "github.com/peerforge/p2p-node/internal/pb"
	"github.com/peerforge/p2p-node/internal/transport"
)

func TestGRPCServerRejectsNonLoopback(t *testing.T) {
	cfg := config.Default()
	cfg.GRPCAddr = "0.0.0.0:9090"
	id, _, _ := identity.LoadOrCreate(filepath.Join(t.TempDir(), "id.key"))
	h, err := transport.NewHost(context.Background(), id, config.Default())
	if err != nil {
		t.Fatalf("NewHost() error = %v", err)
	}
	defer func() { _ = h.Close() }()

	if _, err := Start(cfg, id, h, nil, nil); err == nil {
		t.Fatal("expected non-loopback GRPCAddr to be rejected")
	}
}

func TestGRPCBridgeEndToEndAcrossTwoNodes(t *testing.T) {
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()

	startBridgeNode := func(name string, provider transport.GitPackStreamProvider) (*identity.Identity, *transport.Host, *Server, pb.P2PNodeServiceClient) {
		id, _, err := identity.LoadOrCreate(filepath.Join(t.TempDir(), name+".key"))
		if err != nil {
			t.Fatalf("LoadOrCreate(%s) error = %v", name, err)
		}
		cfg := config.Default()
		cfg.GRPCAddr = "127.0.0.1:0"

		h, err := transport.NewHost(ctx, id, cfg)
		if err != nil {
			t.Fatalf("NewHost(%s) error = %v", name, err)
		}
		gs, err := discovery.NewGossipService(ctx, h.Libp2pHost(), id, cfg)
		if err != nil {
			t.Fatalf("NewGossipService(%s) error = %v", name, err)
		}
		repoGs, err := discovery.NewRepoGossipService(ctx, gs.PubSub(), id, cfg)
		if err != nil {
			t.Fatalf("NewRepoGossipService(%s) error = %v", name, err)
		}
		gitSvc := transport.NewGitStreamService(h.Libp2pHost(), cfg.GitStreamTimeout, cfg.GitStreamMaxSize, provider)
		srv, err := Start(cfg, id, h, repoGs, gitSvc)
		if err != nil {
			t.Fatalf("grpcserver.Start(%s) error = %v", name, err)
		}

		conn, err := grpc.NewClient(srv.Addr(), grpc.WithTransportCredentials(insecure.NewCredentials()))
		if err != nil {
			t.Fatalf("grpc.NewClient(%s) error = %v", name, err)
		}
		t.Cleanup(func() {
			_ = conn.Close()
			srv.Close()
			_ = repoGs.Close()
			_ = gs.Close()
			_ = h.Close()
		})
		return id, h, srv, pb.NewP2PNodeServiceClient(conn)
	}

	wantPack := []byte("PACK-FROM-NODE-A")
	wantSigRef := []byte(`{"version":1,"rid":"1111"}`)
	_, hA, _, clientA := startBridgeNode("node-a", func(_ context.Context, _ peer.ID, req transport.GitPackRequest, sendHeader func([]byte) error, sendChunk func([]byte) error) error {
		if err := sendHeader(wantSigRef); err != nil {
			return err
		}
		return sendChunk(wantPack)
	})
	_, hB, _, clientB := startBridgeNode("node-b", nil)

	if _, err := hA.Connect(ctx, hB.FullAddrs()[0]); err != nil {
		t.Fatalf("Connect() error = %v", err)
	}
	time.Sleep(300 * time.Millisecond)

	// 1. GetNodeInfo
	infoA, err := clientA.GetNodeInfo(ctx, &pb.GetNodeInfoRequest{})
	if err != nil {
		t.Fatalf("GetNodeInfo() error = %v", err)
	}
	if infoA.GetPeerId() != hA.PeerID().String() || len(infoA.GetPublicKeyRaw()) != 32 {
		t.Fatalf("unexpected GetNodeInfo: %+v", infoA)
	}

	// 2. SignPayload & VerifyPayload
	payload := []byte("peerforge:sigref:v1\x00{}")
	signResp, err := clientA.SignPayload(ctx, &pb.SignPayloadRequest{Payload: payload})
	if err != nil {
		t.Fatalf("SignPayload() error = %v", err)
	}
	verifyResp, err := clientB.VerifyPayload(ctx, &pb.VerifyPayloadRequest{
		PeerId:    hA.PeerID().String(),
		Payload:   payload,
		Signature: signResp.GetSignature(),
	})
	if err != nil || !verifyResp.GetValid() {
		t.Fatalf("VerifyPayload() valid=%v err=%v", verifyResp.GetValid(), err)
	}

	// 3. StreamRepositoryAnnouncements & PublishRepositoryAnnouncement
	streamCtx, streamCancel := context.WithCancel(ctx)
	defer streamCancel()
	stream, err := clientB.StreamRepositoryAnnouncements(streamCtx, &pb.StreamRepositoryAnnouncementsRequest{})
	if err != nil {
		t.Fatalf("StreamRepositoryAnnouncements() error = %v", err)
	}
	time.Sleep(100 * time.Millisecond)

	rid := "1111111111111111111111111111111111111111111111111111111111111111"
	digest := "2222222222222222222222222222222222222222222222222222222222222222"
	if _, err := clientA.PublishRepositoryAnnouncement(ctx, &pb.PublishRepositoryAnnouncementRequest{
		Rid:        rid,
		RefsDigest: digest,
	}); err != nil {
		t.Fatalf("PublishRepositoryAnnouncement() error = %v", err)
	}

	ev, err := stream.Recv()
	if err != nil {
		t.Fatalf("stream.Recv() error = %v", err)
	}
	if ev.GetRid() != rid || ev.GetRefsDigest() != digest || ev.GetSenderPeerId() != hA.PeerID().String() {
		t.Fatalf("unexpected streamed event: %+v", ev)
	}

	// 4. Streaming FetchGitPack over libp2p /peerforge/git/1.0.0
	packStream, err := clientB.FetchGitPack(ctx, &pb.FetchGitPackRequest{
		TargetPeerId: hA.PeerID().String(),
		Rid:          rid,
		WantRefs:     []string{"refs/heads/main"},
	})
	if err != nil {
		t.Fatalf("FetchGitPack() error = %v", err)
	}
	var gotSigRef []byte
	var gotPack bytes.Buffer
	for {
		chunk, recvErr := packStream.Recv()
		if errors.Is(recvErr, io.EOF) {
			break
		}
		if recvErr != nil {
			t.Fatalf("packStream.Recv() error = %v", recvErr)
		}
		if len(chunk.GetSigrefJson()) > 0 {
			gotSigRef = append([]byte(nil), chunk.GetSigrefJson()...)
		}
		if len(chunk.GetData()) > 0 {
			gotPack.Write(chunk.GetData())
		}
	}
	if !bytes.Equal(gotPack.Bytes(), wantPack) || !bytes.Equal(gotSigRef, wantSigRef) {
		t.Fatalf("unexpected pack response: pack=%q sigref=%q", gotPack.String(), string(gotSigRef))
	}
}
