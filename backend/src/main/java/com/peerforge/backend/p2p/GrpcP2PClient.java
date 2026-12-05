package com.peerforge.backend.p2p;

import com.peerforge.backend.common.InvalidRequestException;
import com.peerforge.backend.p2p.grpc.FetchGitPackRequest;
import com.peerforge.backend.p2p.grpc.GitPackChunk;
import com.peerforge.backend.p2p.grpc.GetNodeInfoRequest;
import com.peerforge.backend.p2p.grpc.GetNodeInfoResponse;
import com.peerforge.backend.p2p.grpc.P2PNodeServiceGrpc;
import com.peerforge.backend.p2p.grpc.PublishRepositoryAnnouncementRequest;
import com.peerforge.backend.p2p.grpc.RepositoryAnnouncementEvent;
import com.peerforge.backend.p2p.grpc.SignPayloadRequest;
import com.peerforge.backend.p2p.grpc.StreamRepositoryAnnouncementsRequest;
import io.grpc.Context;
import io.grpc.ManagedChannel;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

@Component
public class GrpcP2PClient implements P2PClient {

    private final P2PProperties properties;
    private volatile ManagedChannel channel;

    public GrpcP2PClient(P2PProperties properties) {
        this.properties = properties;
    }

    private P2PNodeServiceGrpc.P2PNodeServiceBlockingStub blockingStub() {
        ManagedChannel ch = getOrCreateChannel();
        return P2PNodeServiceGrpc.newBlockingStub(ch).withDeadlineAfter(30, TimeUnit.SECONDS);
    }

    private ManagedChannel getOrCreateChannel() {
        ManagedChannel existing = this.channel;
        if (existing != null && !existing.isShutdown()) {
            return existing;
        }
        synchronized (this) {
            if (this.channel == null || this.channel.isShutdown()) {
                HostPort hp = parseLoopback(properties.getNodeGrpcAddr());
                int maxBytes = Math.max(1024 * 1024 + 64 * 1024, properties.getMaxPackMessageBytes() + 64 * 1024);
                this.channel = NettyChannelBuilder.forAddress(hp.host(), hp.port())
                        .usePlaintext()
                        .maxInboundMessageSize(maxBytes)
                        .build();
            }
            return this.channel;
        }
    }

    @Override
    public NodeInfo getNodeInfo() {
        GetNodeInfoResponse resp = blockingStub().getNodeInfo(GetNodeInfoRequest.getDefaultInstance());
        return new NodeInfo(
                resp.getPeerId(),
                resp.getListenAddrsList(),
                resp.getConnectedPeersList(),
                resp.getPublicKeyRaw().toByteArray()
        );
    }

    @Override
    public byte[] signPayload(byte[] payload) {
        return blockingStub()
                .signPayload(SignPayloadRequest.newBuilder()
                        .setPayload(com.google.protobuf.ByteString.copyFrom(payload))
                        .build())
                .getSignature()
                .toByteArray();
    }

    @Override
    public void publishRepositoryAnnouncement(String rid, String refsDigest) {
        blockingStub().publishRepositoryAnnouncement(
                PublishRepositoryAnnouncementRequest.newBuilder()
                        .setRid(rid)
                        .setRefsDigest(refsDigest)
                        .build()
        );
    }

    @Override
    public FetchedPackFile fetchGitPackStream(String targetPeerId, String rid, List<String> wantRefs, List<String> haveOids) {
        FetchGitPackRequest.Builder req = FetchGitPackRequest.newBuilder()
                .setTargetPeerId(targetPeerId)
                .setRid(rid);
        if (wantRefs != null) {
            req.addAllWantRefs(wantRefs);
        }
        if (haveOids != null) {
            req.addAllHaveOids(haveOids);
        }

        Path tempFile;
        try {
            tempFile = Files.createTempFile("peerforge-pack-", ".pack");
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to allocate temporary packfile", e);
        }

        try {
            byte[] sigrefJson = new byte[0];
            Iterator<GitPackChunk> chunks = blockingStub().fetchGitPack(req.build());
            try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(tempFile))) {
                while (chunks.hasNext()) {
                    GitPackChunk chunk = chunks.next();
                    if (!chunk.getSigrefJson().isEmpty() && sigrefJson.length == 0) {
                        sigrefJson = chunk.getSigrefJson().toByteArray();
                    }
                    if (!chunk.getData().isEmpty()) {
                        chunk.getData().writeTo(out);
                    }
                }
            }
            return new FetchedPackFile(tempFile, sigrefJson);
        } catch (Throwable t) {
            try {
                Files.deleteIfExists(tempFile);
            } catch (IOException suppressed) {
                t.addSuppressed(suppressed);
            }
            if (t instanceof IOException ioEx) {
                throw new UncheckedIOException("Failed to stream packfile to temp file", ioEx);
            }
            if (t instanceof RuntimeException rt) {
                throw rt;
            }
            throw new RuntimeException(t);
        }
    }

    public Context.CancellableContext streamAnnouncements(Consumer<RepositoryAnnouncementEvent> handler) {
        Context.CancellableContext cancellable = Context.current().withCancellation();
        ManagedChannel ch = getOrCreateChannel();
        P2PNodeServiceGrpc.P2PNodeServiceBlockingStub stub = P2PNodeServiceGrpc.newBlockingStub(ch);

        cancellable.run(() -> {
            Iterator<RepositoryAnnouncementEvent> it = stub.streamRepositoryAnnouncements(
                    StreamRepositoryAnnouncementsRequest.getDefaultInstance());
            while (it.hasNext()) {
                handler.accept(it.next());
            }
        });
        return cancellable;
    }

    @PreDestroy
    public void shutdown() {
        ManagedChannel ch = this.channel;
        if (ch != null) {
            ch.shutdownNow();
        }
    }

    static HostPort parseLoopback(String addr) {
        if (addr == null || addr.isBlank()) {
            throw new InvalidRequestException("gRPC address must not be blank");
        }
        int lastColon = addr.lastIndexOf(':');
        if (lastColon <= 0 || lastColon == addr.length() - 1) {
            throw new InvalidRequestException("Invalid host:port address: " + addr);
        }
        String host = addr.substring(0, lastColon).trim();
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        int port = Integer.parseInt(addr.substring(lastColon + 1).trim());
        try {
            InetAddress inet = InetAddress.getByName(host);
            if (!inet.isLoopbackAddress()) {
                throw new InvalidRequestException("Refusing non-loopback gRPC address: " + addr);
            }
        } catch (UnknownHostException e) {
            throw new InvalidRequestException("Invalid loopback host: " + host, e);
        }
        return new HostPort(host, port);
    }

    record HostPort(String host, int port) {
    }
}
