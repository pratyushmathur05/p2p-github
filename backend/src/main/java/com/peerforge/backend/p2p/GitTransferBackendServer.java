package com.peerforge.backend.p2p;

import com.google.protobuf.ByteString;
import com.peerforge.backend.git.GitPackService;
import com.peerforge.backend.p2p.grpc.GitTransferBackendGrpc;
import com.peerforge.backend.p2p.grpc.ServeGitPackRequest;
import com.peerforge.backend.p2p.grpc.ServeGitPackResponse;
import com.peerforge.backend.repositories.sigref.SigRefService;
import com.peerforge.backend.repositories.sigref.SignedRefInventory;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.StreamObserver;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Optional;

@Component
@ConditionalOnProperty(prefix = "peerforge.p2p", name = "enabled", havingValue = "true")
public class GitTransferBackendServer extends GitTransferBackendGrpc.GitTransferBackendImplBase {

    private final P2PProperties properties;
    private final P2PClient p2pClient;
    private final GitPackService gitPackService;
    private final SigRefService sigRefService;
    private Server server;

    public GitTransferBackendServer(
            P2PProperties properties,
            P2PClient p2pClient,
            GitPackService gitPackService,
            SigRefService sigRefService
    ) {
        this.properties = properties;
        this.p2pClient = p2pClient;
        this.gitPackService = gitPackService;
        this.sigRefService = sigRefService;
    }

    @PostConstruct
    public void start() throws IOException {
        GrpcP2PClient.HostPort hp = GrpcP2PClient.parseLoopback(properties.getGitBackendAddr());
        int maxBytes = properties.getMaxPackMessageBytes() + 64 * 1024;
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
    public void serveGitPack(ServeGitPackRequest request, StreamObserver<ServeGitPackResponse> responseObserver) {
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

            byte[] packBytes = gitPackService.exportPack(rid, request.getWantRefsList(), request.getHaveOidsList());
            byte[] sigRefBytes = sigRefService.serialize(sigRef.get());

            responseObserver.onNext(ServeGitPackResponse.newBuilder()
                    .setPackfile(ByteString.copyFrom(packBytes))
                    .setSigrefJson(ByteString.copyFrom(sigRefBytes))
                    .build());
            responseObserver.onCompleted();
        } catch (Exception e) {
            responseObserver.onError(Status.INVALID_ARGUMENT
                    .withDescription(e.getMessage())
                    .asRuntimeException());
        }
    }
}
