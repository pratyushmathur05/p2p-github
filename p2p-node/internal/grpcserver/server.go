package grpcserver

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"strings"
	"sync"
	"time"

	"github.com/libp2p/go-libp2p/core/peer"
	"google.golang.org/grpc"
	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/credentials/insecure"
	"google.golang.org/grpc/status"

	"github.com/peerforge/p2p-node/internal/config"
	"github.com/peerforge/p2p-node/internal/discovery"
	"github.com/peerforge/p2p-node/internal/identity"
	pb "github.com/peerforge/p2p-node/internal/pb"
	"github.com/peerforge/p2p-node/internal/transport"
)

// Server exposes the narrow loopback-only P2PNodeService gRPC bridge to the local Java backend.
type Server struct {
	pb.UnimplementedP2PNodeServiceServer

	id         *identity.Identity
	host       *transport.Host
	repoGossip *discovery.RepoGossipService
	gitStream  *transport.GitStreamService

	grpcSrv  *grpc.Server
	listener net.Listener
	wg       sync.WaitGroup
}

// Start validates that cfg.GRPCAddr is a loopback address, starts the gRPC server, and returns it.
func Start(
	cfg config.Config,
	id *identity.Identity,
	h *transport.Host,
	repoGossip *discovery.RepoGossipService,
	gitStream *transport.GitStreamService,
) (*Server, error) {
	if err := ensureLoopback(cfg.GRPCAddr); err != nil {
		return nil, err
	}
	if id == nil || h == nil {
		return nil, errors.New("identity and host are required for gRPC server")
	}

	ln, err := net.Listen("tcp", cfg.GRPCAddr)
	if err != nil {
		return nil, fmt.Errorf("listen gRPC on %q: %w", cfg.GRPCAddr, err)
	}

	// Each gRPC chunk is bounded by MaxGitChunkFrame + envelope headroom; total pack size is enforced by gitStream.
	grpcSrv := grpc.NewServer(
		grpc.MaxRecvMsgSize(transport.MaxGitChunkFrame+64*1024),
		grpc.MaxSendMsgSize(transport.MaxGitChunkFrame+64*1024),
	)

	s := &Server{
		id:         id,
		host:       h,
		repoGossip: repoGossip,
		gitStream:  gitStream,
		grpcSrv:    grpcSrv,
		listener:   ln,
	}
	pb.RegisterP2PNodeServiceServer(grpcSrv, s)

	s.wg.Add(1)
	go func() {
		defer s.wg.Done()
		_ = grpcSrv.Serve(ln)
	}()

	return s, nil
}

// Addr returns the bound loopback address (useful when configured with port 0).
func (s *Server) Addr() string {
	return s.listener.Addr().String()
}

// Close gracefully stops the gRPC server.
func (s *Server) Close() {
	if s.grpcSrv != nil {
		s.grpcSrv.GracefulStop()
	}
	s.wg.Wait()
}

func (s *Server) GetNodeInfo(_ context.Context, _ *pb.GetNodeInfoRequest) (*pb.GetNodeInfoResponse, error) {
	pubRaw, err := s.id.PublicKey().Raw()
	if err != nil {
		return nil, status.Errorf(codes.Internal, "extract public key: %v", err)
	}

	conns := s.host.Libp2pHost().Network().Peers()
	connected := make([]string, 0, len(conns))
	for _, p := range conns {
		if p != s.host.PeerID() {
			connected = append(connected, p.String())
		}
	}

	return &pb.GetNodeInfoResponse{
		PeerId:         s.host.PeerID().String(),
		ListenAddrs:    s.host.FullAddrs(),
		ConnectedPeers: connected,
		PublicKeyRaw:   pubRaw,
	}, nil
}

func (s *Server) SignPayload(_ context.Context, req *pb.SignPayloadRequest) (*pb.SignPayloadResponse, error) {
	if len(req.GetPayload()) == 0 {
		return nil, status.Error(codes.InvalidArgument, "payload must not be empty")
	}
	sig, err := s.id.Sign(req.GetPayload())
	if err != nil {
		return nil, status.Errorf(codes.Internal, "sign payload: %v", err)
	}
	return &pb.SignPayloadResponse{Signature: sig}, nil
}

func (s *Server) VerifyPayload(_ context.Context, req *pb.VerifyPayloadRequest) (*pb.VerifyPayloadResponse, error) {
	pid, err := peer.Decode(req.GetPeerId())
	if err != nil {
		return &pb.VerifyPayloadResponse{Valid: false, Error: "invalid peer_id"}, nil
	}
	pubKey, err := pid.ExtractPublicKey()
	if err != nil {
		return &pb.VerifyPayloadResponse{Valid: false, Error: err.Error()}, nil
	}
	if err := identity.VerifyWithPeerID(pid, pubKey, req.GetPayload(), req.GetSignature()); err != nil {
		return &pb.VerifyPayloadResponse{Valid: false, Error: err.Error()}, nil
	}
	return &pb.VerifyPayloadResponse{Valid: true}, nil
}

func (s *Server) PublishRepositoryAnnouncement(ctx context.Context, req *pb.PublishRepositoryAnnouncementRequest) (*pb.PublishRepositoryAnnouncementResponse, error) {
	if s.repoGossip == nil {
		return nil, status.Error(codes.FailedPrecondition, "repository gossip service not initialized")
	}
	if err := s.repoGossip.Publish(ctx, req.GetRid(), req.GetRefsDigest()); err != nil {
		if errors.Is(err, discovery.ErrInvalidRepoAnnouncement) {
			return nil, status.Error(codes.InvalidArgument, err.Error())
		}
		return nil, status.Errorf(codes.Internal, "publish repository announcement: %v", err)
	}
	return &pb.PublishRepositoryAnnouncementResponse{Published: true}, nil
}

func (s *Server) StreamRepositoryAnnouncements(_ *pb.StreamRepositoryAnnouncementsRequest, stream pb.P2PNodeService_StreamRepositoryAnnouncementsServer) error {
	if s.repoGossip == nil {
		return status.Error(codes.FailedPrecondition, "repository gossip service not initialized")
	}
	ch, unsub := s.repoGossip.Subscribe()
	defer unsub()

	ctx := stream.Context()
	for {
		select {
		case <-ctx.Done():
			return nil
		case ann, ok := <-ch:
			if !ok {
				return nil
			}
			ev := &pb.RepositoryAnnouncementEvent{
				Version:      uint32(ann.Version),
				Type:         ann.Type,
				Rid:          ann.RID,
				SenderPeerId: ann.SenderPeerID,
				RefsDigest:   ann.RefsDigest,
				Timestamp:    ann.Timestamp,
				Nonce:        ann.Nonce,
				Signature:    ann.Signature,
			}
			if err := stream.Send(ev); err != nil {
				return err
			}
		}
	}
}

func (s *Server) FetchGitPack(req *pb.FetchGitPackRequest, stream pb.P2PNodeService_FetchGitPackServer) error {
	if s.gitStream == nil {
		return status.Error(codes.FailedPrecondition, "git stream service not initialized")
	}
	targetID, err := peer.Decode(req.GetTargetPeerId())
	if err != nil {
		return status.Errorf(codes.InvalidArgument, "invalid target_peer_id: %v", err)
	}

	err = s.gitStream.FetchGitPackStream(
		stream.Context(),
		targetID,
		transport.GitPackRequest{
			RID:      req.GetRid(),
			WantRefs: req.GetWantRefs(),
			HaveOIDs: req.GetHaveOids(),
		},
		func(sigRefJSON []byte) error {
			return stream.Send(&pb.GitPackChunk{SigrefJson: sigRefJSON})
		},
		func(chunk []byte) error {
			return stream.Send(&pb.GitPackChunk{Data: chunk})
		},
	)
	if err != nil {
		return status.Errorf(codes.Unavailable, "fetch git pack from %s: %v", targetID, err)
	}
	return nil
}

// NewGRPCGitPackProvider returns a GitPackStreamProvider that relays incoming /peerforge/git/1.0.0
// requests to Java's local GitTransferBackend streaming gRPC server on loopback.
func NewGRPCGitPackProvider(backendAddr string, timeout time.Duration, maxSize int) (transport.GitPackStreamProvider, func(), error) {
	if strings.TrimSpace(backendAddr) == "" {
		return nil, func() {}, nil
	}
	if err := ensureLoopback(backendAddr); err != nil {
		return nil, nil, err
	}

	conn, err := grpc.NewClient(
		backendAddr,
		grpc.WithTransportCredentials(insecure.NewCredentials()),
		grpc.WithDefaultCallOptions(
			grpc.MaxCallRecvMsgSize(transport.MaxGitChunkFrame+64*1024),
			grpc.MaxCallSendMsgSize(transport.MaxGitChunkFrame+64*1024),
		),
	)
	if err != nil {
		return nil, nil, fmt.Errorf("create gRPC client to git backend %q: %w", backendAddr, err)
	}

	client := pb.NewGitTransferBackendClient(conn)
	provider := func(
		ctx context.Context,
		requester peer.ID,
		req transport.GitPackRequest,
		sendHeader func(sigRefJSON []byte) error,
		sendChunk func(chunk []byte) error,
	) error {
		callCtx, cancel := context.WithTimeout(ctx, timeout)
		defer cancel()

		stream, err := client.ServeGitPack(callCtx, &pb.ServeGitPackRequest{
			RequesterPeerId: requester.String(),
			Rid:             req.RID,
			WantRefs:        req.WantRefs,
			HaveOids:        req.HaveOIDs,
		})
		if err != nil {
			return err
		}

		headerSent := false
		for {
			chunk, err := stream.Recv()
			if errors.Is(err, io.EOF) {
				return nil
			}
			if err != nil {
				return err
			}
			if !headerSent {
				if err := sendHeader(chunk.GetSigrefJson()); err != nil {
					return err
				}
				headerSent = true
			}
			if len(chunk.GetData()) > 0 {
				if err := sendChunk(chunk.GetData()); err != nil {
					return err
				}
			}
		}
	}
	cleanup := func() { _ = conn.Close() }
	return provider, cleanup, nil
}

func ensureLoopback(addr string) error {
	host, _, err := net.SplitHostPort(strings.TrimSpace(addr))
	if err != nil {
		return fmt.Errorf("invalid loopback address %q: %w", addr, err)
	}
	if host == "localhost" {
		return nil
	}
	ip := net.ParseIP(host)
	if ip == nil || !ip.IsLoopback() {
		return fmt.Errorf("refusing non-loopback gRPC bind/target address %q", addr)
	}
	return nil
}
