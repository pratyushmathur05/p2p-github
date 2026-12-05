package transport

import (
	"context"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"time"

	"github.com/libp2p/go-libp2p/core/host"
	"github.com/libp2p/go-libp2p/core/network"
	"github.com/libp2p/go-libp2p/core/peer"
	"github.com/libp2p/go-libp2p/core/protocol"
)

const (
	// GitStreamProtocolID is the libp2p stream protocol used to relay Git packfiles and sigrefs.
	GitStreamProtocolID protocol.ID = "/peerforge/git/1.0.0"

	maxGitRequestSize = 64 * 1024 // 64 KiB cap on incoming request metadata
)

var (
	ErrNoGitBackend     = errors.New("no git transfer backend configured")
	ErrGitStreamTooBig  = errors.New("git stream payload exceeds maximum size")
	ErrGitRemoteFailure = errors.New("remote peer rejected git pack request")
)

// GitPackRequest is sent over /peerforge/git/1.0.0 by a peer fetching a repository.
type GitPackRequest struct {
	RID      string   `json:"rid"`
	WantRefs []string `json:"want_refs,omitempty"`
	HaveOIDs []string `json:"have_oids,omitempty"`
}

// GitPackResponse is returned over /peerforge/git/1.0.0 by the serving peer.
type GitPackResponse struct {
	Packfile   []byte `json:"packfile,omitempty"`
	SigRefJSON []byte `json:"sigref_json,omitempty"`
	Error      string `json:"error,omitempty"`
}

// GitPackProvider supplies packfile + sigref bytes for an incoming /peerforge/git/1.0.0 request.
// In production, Go delegates this to Java's local GitTransferBackend gRPC service.
type GitPackProvider func(ctx context.Context, requester peer.ID, req GitPackRequest) (GitPackResponse, error)

// GitStreamService relays raw Git packfile + sigref payloads over /peerforge/git/1.0.0 without parsing Git objects.
type GitStreamService struct {
	h        host.Host
	timeout  time.Duration
	maxSize  int
	provider GitPackProvider
}

// NewGitStreamService creates and registers a /peerforge/git/1.0.0 stream relay on h.
func NewGitStreamService(h host.Host, timeout time.Duration, maxSize int, provider GitPackProvider) *GitStreamService {
	svc := &GitStreamService{
		h:        h,
		timeout:  timeout,
		maxSize:  maxSize,
		provider: provider,
	}
	h.SetStreamHandler(GitStreamProtocolID, svc.handleStream)
	return svc
}

// FetchGitPack opens a /peerforge/git/1.0.0 stream to target, sends req, and reads the packfile + sigref response.
func (g *GitStreamService) FetchGitPack(ctx context.Context, target peer.ID, req GitPackRequest) (GitPackResponse, error) {
	if target == "" {
		return GitPackResponse{}, errors.New("target peer ID is empty")
	}
	if req.RID == "" {
		return GitPackResponse{}, errors.New("repository RID is empty")
	}

	streamCtx := ctx
	var cancel context.CancelFunc
	if _, hasDeadline := ctx.Deadline(); !hasDeadline && g.timeout > 0 {
		streamCtx, cancel = context.WithTimeout(ctx, g.timeout)
		defer cancel()
	}

	s, err := g.h.NewStream(streamCtx, target, GitStreamProtocolID)
	if err != nil {
		return GitPackResponse{}, fmt.Errorf("open git stream to %s: %w", target, err)
	}
	defer func() { _ = s.Close() }()

	_ = s.SetDeadline(time.Now().Add(g.timeout))

	if err := writeLenPrefixedJSON(s, req, maxGitRequestSize); err != nil {
		_ = s.Reset()
		return GitPackResponse{}, fmt.Errorf("write git pack request: %w", err)
	}
	if err := s.CloseWrite(); err != nil {
		_ = s.Reset()
		return GitPackResponse{}, fmt.Errorf("close git request write side: %w", err)
	}

	var resp GitPackResponse
	if err := readLenPrefixedJSON(s, &resp, g.maxSize); err != nil {
		_ = s.Reset()
		return GitPackResponse{}, fmt.Errorf("read git pack response: %w", err)
	}
	if resp.Error != "" {
		return GitPackResponse{}, fmt.Errorf("%w: %s", ErrGitRemoteFailure, resp.Error)
	}
	return resp, nil
}

func (g *GitStreamService) handleStream(s network.Stream) {
	defer func() { _ = s.Close() }()

	if err := s.SetDeadline(time.Now().Add(g.timeout)); err != nil {
		_ = s.Reset()
		return
	}

	var req GitPackRequest
	if err := readLenPrefixedJSON(s, &req, maxGitRequestSize); err != nil {
		_ = s.Reset()
		return
	}

	if g.provider == nil {
		_ = writeLenPrefixedJSON(s, GitPackResponse{Error: ErrNoGitBackend.Error()}, g.maxSize)
		_ = s.CloseWrite()
		return
	}

	ctx, cancel := context.WithTimeout(context.Background(), g.timeout)
	defer cancel()

	resp, err := g.provider(ctx, s.Conn().RemotePeer(), req)
	if err != nil {
		_ = writeLenPrefixedJSON(s, GitPackResponse{Error: err.Error()}, g.maxSize)
		_ = s.CloseWrite()
		return
	}

	if err := writeLenPrefixedJSON(s, resp, g.maxSize); err != nil {
		_ = s.Reset()
		return
	}
	_ = s.CloseWrite()
}

func writeLenPrefixedJSON(w io.Writer, v any, maxSize int) error {
	data, err := json.Marshal(v)
	if err != nil {
		return err
	}
	if len(data) == 0 || len(data) > maxSize {
		return fmt.Errorf("%w: %d bytes (max %d)", ErrGitStreamTooBig, len(data), maxSize)
	}
	var hdr [4]byte
	binary.BigEndian.PutUint32(hdr[:], uint32(len(data)))
	if _, err := w.Write(hdr[:]); err != nil {
		return err
	}
	_, err = w.Write(data)
	return err
}

func readLenPrefixedJSON(r io.Reader, dst any, maxSize int) error {
	var hdr [4]byte
	if _, err := io.ReadFull(r, hdr[:]); err != nil {
		return err
	}
	size := binary.BigEndian.Uint32(hdr[:])
	if size == 0 || int(size) > maxSize {
		return fmt.Errorf("%w: %d bytes (max %d)", ErrGitStreamTooBig, size, maxSize)
	}
	buf := make([]byte, size)
	if _, err := io.ReadFull(r, buf); err != nil {
		return err
	}
	return json.Unmarshal(buf, dst)
}
