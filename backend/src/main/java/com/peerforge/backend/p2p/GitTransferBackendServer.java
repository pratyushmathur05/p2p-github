package com.peerforge.backend.p2p;

import com.google.protobuf.ByteString;
import com.peerforge.backend.git.GitPackService;
import com.peerforge.backend.p2p.grpc.GitPackChunk;
import com.peerforge.backend.p2p.grpc.GitTransferBackendGrpc;
import com.peerforge.backend.p2p.grpc.ServeGitPackRequest;
import com.peerforge.backend.repositories.sigref.SigRefService;
import com.peerforge.backend.repositories.sigref.SignedRefInventory;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.StreamObserver;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Optional;

@Component
@ConditionalOnProperty(prefix = "peerforge.p2p", name = "enabled", havingValue = "true")
public class GitTransferBackendServer extends GitTransferBackendGrpc.GitTransferBackendImplBase {

    public static final int DEFAULT_CHUNK_SIZE_BYTES = 512 * 1024; // 512 KiB

    private final P2PProperties properties;
    private final P2PClient p2pClient;
    private final GitPackService gitPackService;
    private final SigRefService sigRefService;
    private final int chunkSizeBytes;
    private Server server;

    @Autowired
    public GitTransferBackendServer(
            P2PProperties properties,
            P2PClient p2pClient,
            GitPackService gitPackService,
            SigRefService sigRefService
    ) {
        this(properties, p2pClient, gitPackService, sigRefService, DEFAULT_CHUNK_SIZE_BYTES);
    }

    public GitTransferBackendServer(
            P2PProperties properties,
            P2PClient p2pClient,
            GitPackService gitPackService,
            SigRefService sigRefService,
            int chunkSizeBytes
    ) {
        if (chunkSizeBytes <= 0) {
            throw new IllegalArgumentException("chunkSizeBytes must be positive");
        }
        this.properties = properties;
        this.p2pClient = p2pClient;
        this.gitPackService = gitPackService;
        this.sigRefService = sigRefService;
        this.chunkSizeBytes = chunkSizeBytes;
    }

    @PostConstruct
    public void start() throws IOException {
        GrpcP2PClient.HostPort hp = GrpcP2PClient.parseLoopback(properties.getGitBackendAddr());
        int maxBytes = Math.max(1024 * 1024 + 64 * 1024, properties.getMaxPackMessageBytes() + 64 * 1024);
        InetSocketAddress bindAddr = new InetSocketAddress(InetAddress.getByName(hp.host()), hp.port());

        this.server = NettyServerBuilder.forAddress(bindAddr)
                .addService(this)
                .maxInboundMessageSize(maxBytes)
                .build()
                .start();
    }

    @PreDestroy
    public void stop() {
        if (this.server != null) {
            this.server.shutdownNow();
        }
    }

    public int getBoundPort() {
        return server != null ? server.getPort() : -1;
    }

    @Override
    public void serveGitPack(ServeGitPackRequest request, StreamObserver<GitPackChunk> responseObserver) {
        try {
            String rid = request.getRid();
            String localPeerId = p2pClient.getNodeInfo().peerId();

            Optional<SignedRefInventory> sigRef = sigRefService.loadFromRepo(rid, localPeerId);
            if (sigRef.isEmpty()) {
                responseObserver.onError(Status.NOT_FOUND
                        .withDescription("No signed reference inventory found for RID " + rid)
                        .asRuntimeException());
                return;
            }

            byte[] sigRefBytes = sigRefService.serialize(sigRef.get());
            responseObserver.onNext(GitPackChunk.newBuilder()
                    .setSigrefJson(ByteString.copyFrom(sigRefBytes))
                    .build());

            try (ChunkingStreamObserverOutputStream chunkOut =
                         new ChunkingStreamObserverOutputStream(responseObserver, chunkSizeBytes)) {
                gitPackService.exportPackToStream(rid, request.getWantRefsList(), request.getHaveOidsList(), chunkOut);
            }
            responseObserver.onCompleted();
        } catch (Exception e) {
            responseObserver.onError(Status.INVALID_ARGUMENT
                    .withDescription(e.getMessage())
                    .asRuntimeException());
        }
    }

    private static final class ChunkingStreamObserverOutputStream extends OutputStream {

        private final StreamObserver<GitPackChunk> observer;
        private final byte[] buffer;
        private int pos;
        private boolean closed;

        private ChunkingStreamObserverOutputStream(StreamObserver<GitPackChunk> observer, int chunkSize) {
            this.observer = observer;
            this.buffer = new byte[chunkSize];
        }

        @Override
        public void write(int b) throws IOException {
            ensureOpen();
            buffer[pos++] = (byte) b;
            if (pos == buffer.length) {
                flushChunk();
            }
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            ensureOpen();
            int remaining = len;
            int offset = off;
            while (remaining > 0) {
                int space = buffer.length - pos;
                int toCopy = Math.min(space, remaining);
                System.arraycopy(b, offset, buffer, pos, toCopy);
                pos += toCopy;
                offset += toCopy;
                remaining -= toCopy;
                if (pos == buffer.length) {
                    flushChunk();
                }
            }
        }

        @Override
        public void flush() throws IOException {
            ensureOpen();
            flushChunk();
        }

        @Override
        public void close() throws IOException {
            if (!closed) {
                flushChunk();
                closed = true;
            }
        }

        private void flushChunk() {
            if (pos > 0) {
                observer.onNext(GitPackChunk.newBuilder()
                        .setData(ByteString.copyFrom(buffer, 0, pos))
                        .build());
                pos = 0;
            }
        }

        private void ensureOpen() throws IOException {
            if (closed) {
                throw new IOException("Chunk stream already closed");
            }
        }
    }
}
