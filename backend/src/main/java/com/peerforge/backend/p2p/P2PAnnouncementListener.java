package com.peerforge.backend.p2p;

import com.peerforge.backend.repositories.ReplicationService;
import io.grpc.Context;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicBoolean;

@Component
@ConditionalOnProperty(prefix = "peerforge.p2p", name = "enabled", havingValue = "true")
public class P2PAnnouncementListener {

    private static final Logger log = LoggerFactory.getLogger(P2PAnnouncementListener.class);

    private final GrpcP2PClient grpcClient;
    private final ReplicationService replicationService;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile Context.CancellableContext activeStream;
    private Thread worker;

    public P2PAnnouncementListener(GrpcP2PClient grpcClient, ReplicationService replicationService) {
        this.grpcClient = grpcClient;
        this.replicationService = replicationService;
    }

    @PostConstruct
    public void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        worker = new Thread(this::listenLoop, "peerforge-repo-announcements");
        worker.setDaemon(true);
        worker.start();
    }

    private void listenLoop() {
        String localPeerId = "";
        try {
            localPeerId = grpcClient.getNodeInfo().peerId();
        } catch (Exception e) {
            log.debug("P2P node not immediately ready for GetNodeInfo: {}", e.getMessage());
        }

        while (running.get()) {
            try {
                final String selfPeerId = localPeerId;
                activeStream = grpcClient.streamAnnouncements(ev -> {
                    if (!ev.getSenderPeerId().equals(selfPeerId)) {
                        try {
                            replicationService.syncRepository(ev.getRid(), ev.getSenderPeerId());
                        } catch (Exception syncEx) {
                            log.warn("Auto-sync failed for RID {} from {}: {}", ev.getRid(), ev.getSenderPeerId(), syncEx.getMessage());
                        }
                    }
                });
            } catch (Exception e) {
                if (!running.get()) {
                    return;
                }
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    @PreDestroy
    public void stop() {
        running.set(false);
        Context.CancellableContext stream = activeStream;
        if (stream != null) {
            stream.cancel(null);
        }
        if (worker != null) {
            worker.interrupt();
        }
    }
}
