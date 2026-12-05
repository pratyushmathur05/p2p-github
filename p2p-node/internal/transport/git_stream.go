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
	// GitStreamProtocolID is the libp2p stream protocol used to relay chunked Git packfiles and sigrefs.
	GitStreamProtocolID protocol.ID = "/peerforge/git/1.0.0"

	maxGitRequestSize   = 64 * 1024   // 64 KiB cap on incoming request metadata
	maxGitHeaderSize    = 1024 * 1024 // 1 MiB cap on sigref/error header frame
	MaxGitChunkFrame    = 1024 * 1024 // 1 MiB hard cap per packfile chunk frame
	DefaultGitChunkSize = 512 * 1024  // 512 KiB default outbound chunk size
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

// GitPackHeader is sent as the initial metadata frame before raw packfile chunks.
type GitPackHeader struct {
	SigRefJSON []byte `json:"sigref_json,omitempty"`
	Error      string `json:"error,omitempty"`
}

// GitPackStreamProvider streams sigref metadata and packfile chunks for an incoming /peerforge/git/1.0.0 request.
type GitPackStreamProvider func(
	ctx context.Context,
	requester peer.ID,
	req GitPackRequest,
	sendHeader func(sigRefJSON []byte) error,
	sendChunk func(chunk []byte) error,
) error

// GitStreamService relays chunked Git packfile + sigref payloads over /peerforge/git/1.0.0 without buffering full packfiles.
type GitStreamService struct {
	h        host.Host
	timeout  time.Duration
	maxSize  int
	provider GitPackStreamProvider
}

// NewGitStreamService creates and registers a chunked /peerforge/git/1.0.0 stream relay on h.
func NewGitStreamService(h host.Host, timeout time.Duration, maxSize int, provider GitPackStreamProvider) *GitStreamService {
	svc := &GitStreamService{
		h:        h,
		timeout:  timeout,
		maxSize:  maxSize,
		provider: provider,
	}
	h.SetStreamHandler(GitStreamProtocolID, svc.handleStream)
	return svc
}

// FetchGitPackStream opens a /peerforge/git/1.0.0 stream to target, sends req, and streams sigref + packfile chunks.
func (g *GitStreamService) FetchGitPackStream(
	ctx context.Context,
	target peer.ID,
	req GitPackRequest,
	onHeader func(sigRefJSON []byte) error,
	onChunk func(chunk []byte) error,
) error {
	if target == "" {
		return errors.New("target peer ID is empty")
	}
	if req.RID == "" {
		return errors.New("repository RID is empty")
	}

	streamCtx := ctx
	var cancel context.CancelFunc
	if _, hasDeadline := ctx.Deadline(); !hasDeadline && g.timeout > 0 {
		streamCtx, cancel = context.WithTimeout(ctx, g.timeout)
		defer cancel()
	}

	s, err := g.h.NewStream(network.WithAllowLimitedConn(streamCtx, "peerforge-git-pack"), target, GitStreamProtocolID)
	if err != nil {
		return fmt.Errorf("open git stream to %s: %w", target, err)
	}
	defer func() { _ = s.Close() }()

	if g.timeout > 0 {
		_ = s.SetDeadline(time.Now().Add(g.timeout))
	}

	if err := writeLenPrefixedJSON(s, req, maxGitRequestSize); err != nil {
		_ = s.Reset()
		return fmt.Errorf("write git pack request: %w", err)
	}
	if err := s.CloseWrite(); err != nil {
		_ = s.Reset()
		return fmt.Errorf("close git request write side: %w", err)
	}

	var hdr GitPackHeader
	if err := readLenPrefixedJSON(s, &hdr, maxGitHeaderSize); err != nil {
		_ = s.Reset()
		return fmt.Errorf("read git pack header: %w", err)
	}
	if hdr.Error != "" {
		return fmt.Errorf("%w: %s", ErrGitRemoteFailure, hdr.Error)
	}
	if onHeader != nil {
		if err := onHeader(hdr.SigRefJSON); err != nil {
			_ = s.Reset()
			return err
		}
	}

	var totalBytes int64
	chunkBuf := make([]byte, MaxGitChunkFrame)
	var lenBuf [4]byte

	for {
		if g.timeout > 0 {
			_ = s.SetReadDeadline(time.Now().Add(g.timeout))
		}
		if _, err := io.ReadFull(s, lenBuf[:]); err != nil {
			_ = s.Reset()
			return fmt.Errorf("read git pack chunk length: %w", err)
		}
		n := binary.BigEndian.Uint32(lenBuf[:])
		if n == 0 {
			return nil
		}
		if n > MaxGitChunkFrame {
			_ = s.Reset()
			return fmt.Errorf("%w: chunk size %d exceeds frame cap %d", ErrGitStreamTooBig, n, MaxGitChunkFrame)
		}
		totalBytes += int64(n)
		if g.maxSize > 0 && totalBytes > int64(g.maxSize) {
			_ = s.Reset()
			return fmt.Errorf("%w: total size %d > %d", ErrGitStreamTooBig, totalBytes, g.maxSize)
		}
		if _, err := io.ReadFull(s, chunkBuf[:n]); err != nil {
			_ = s.Reset()
			return fmt.Errorf("read git pack chunk data: %w", err)
		}
		if onChunk != nil {
			if err := onChunk(chunkBuf[:n]); err != nil {
				_ = s.Reset()
				return err
			}
		}
	}
}

func (g *GitStreamService) handleStream(s network.Stream) {
	defer func() { _ = s.Close() }()

	if g.timeout > 0 {
		if err := s.SetDeadline(time.Now().Add(g.timeout)); err != nil {
			_ = s.Reset()
			return
		}
	}

	var req GitPackRequest
	if err := readLenPrefixedJSON(s, &req, maxGitRequestSize); err != nil {
		_ = s.Reset()
		return
	}

	if g.provider == nil {
		_ = writeLenPrefixedJSON(s, GitPackHeader{Error: ErrNoGitBackend.Error()}, maxGitHeaderSize)
		_ = s.CloseWrite()
		return
	}

	ctx, cancel := context.WithTimeout(context.Background(), g.timeout)
	defer cancel()

	headerSent := false
	var totalSent int64

	sendHeader := func(sigRefJSON []byte) error {
		if headerSent {
			return nil
		}
		if g.timeout > 0 {
			_ = s.SetWriteDeadline(time.Now().Add(g.timeout))
		}
		if err := writeLenPrefixedJSON(s, GitPackHeader{SigRefJSON: sigRefJSON}, maxGitHeaderSize); err != nil {
			return err
		}
		headerSent = true
		return nil
	}

	sendChunk := func(chunk []byte) error {
		if !headerSent {
			if err := sendHeader(nil); err != nil {
				return err
			}
		}
		for offset := 0; offset < len(chunk); {
			end := offset + DefaultGitChunkSize
			if end > len(chunk) {
				end = len(chunk)
			}
			slice := chunk[offset:end]
			totalSent += int64(len(slice))
			if g.maxSize > 0 && totalSent > int64(g.maxSize) {
				return fmt.Errorf("%w: total size %d > %d", ErrGitStreamTooBig, totalSent, g.maxSize)
			}
			if g.timeout > 0 {
				_ = s.SetWriteDeadline(time.Now().Add(g.timeout))
			}
			if err := writeRawFrame(s, slice); err != nil {
				return err
			}
			offset = end
		}
		return nil
	}

	if err := g.provider(ctx, s.Conn().RemotePeer(), req, sendHeader, sendChunk); err != nil {
		if !headerSent {
			_ = writeLenPrefixedJSON(s, GitPackHeader{Error: err.Error()}, maxGitHeaderSize)
			_ = s.CloseWrite()
			return
		}
		_ = s.Reset()
		return
	}

	if !headerSent {
		if err := sendHeader(nil); err != nil {
			_ = s.Reset()
			return
		}
	}
	if g.timeout > 0 {
		_ = s.SetWriteDeadline(time.Now().Add(g.timeout))
	}
	var eof [4]byte
	if _, err := s.Write(eof[:]); err != nil {
		_ = s.Reset()
		return
	}
	_ = s.CloseWrite()
}

func writeRawFrame(w io.Writer, data []byte) error {
	var lenBuf [4]byte
	binary.BigEndian.PutUint32(lenBuf[:], uint32(len(data)))
	if _, err := w.Write(lenBuf[:]); err != nil {
		return err
	}
	_, err := w.Write(data)
	return err
}

func writeLenPrefixedJSON(w io.Writer, v any, maxSize int) error {
	payload, err := json.Marshal(v)
	if err != nil {
		return err
	}
	if len(payload) > maxSize {
		return fmt.Errorf("%w: %d > %d", ErrGitStreamTooBig, len(payload), maxSize)
	}
	return writeRawFrame(w, payload)
}

func readLenPrefixedJSON(r io.Reader, dst any, maxSize int) error {
	var lenBuf [4]byte
	if _, err := io.ReadFull(r, lenBuf[:]); err != nil {
		return err
	}
	n := binary.BigEndian.Uint32(lenBuf[:])
	if int(n) > maxSize {
		return fmt.Errorf("%w: %d > %d", ErrGitStreamTooBig, n, maxSize)
	}
	buf := make([]byte, n)
	if _, err := io.ReadFull(r, buf); err != nil {
		return err
	}
	return json.Unmarshal(buf, dst)
}
