package com.peerforge.backend.repositories;

import com.peerforge.backend.common.InvalidRequestException;
import com.peerforge.backend.common.ResourceNotFoundException;
import com.peerforge.backend.git.GitPackService;
import com.peerforge.backend.git.GitRefInfo;
import com.peerforge.backend.git.GitStorageService;
import com.peerforge.backend.p2p.P2PClient;
import com.peerforge.backend.repositories.identity.RepositoryIdService;
import com.peerforge.backend.repositories.identity.RepositoryIdentityDocument;
import com.peerforge.backend.repositories.sigref.SigRefService;
import com.peerforge.backend.repositories.sigref.SignedRefInventory;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.springframework.stereotype.Service;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
public class ReplicationService {

    public record AnnounceResult(
            String rid,
            String peerId,
            String refsDigest,
            int refCount
    ) {
    }

    public record SyncResult(
            String rid,
            List<String> syncedPeers,
            int refsUpdated
    ) {
    }

    private final RepositoryIdService repositoryIdService;
    private final GitStorageService gitStorageService;
    private final GitPackService gitPackService;
    private final SigRefService sigRefService;
    private final RepositoryMetadataStore metadataStore;
    private final RepositoryPeerStore peerStore;
    private final P2PClient p2pClient;

    public ReplicationService(
            RepositoryIdService repositoryIdService,
            GitStorageService gitStorageService,
            GitPackService gitPackService,
            SigRefService sigRefService,
            RepositoryMetadataStore metadataStore,
            RepositoryPeerStore peerStore,
            P2PClient p2pClient
    ) {
        this.repositoryIdService = repositoryIdService;
        this.gitStorageService = gitStorageService;
        this.gitPackService = gitPackService;
        this.sigRefService = sigRefService;
        this.metadataStore = metadataStore;
        this.peerStore = peerStore;
        this.p2pClient = p2pClient;
    }

    public AnnounceResult announceRepository(String rid) {
        repositoryIdService.validateRid(rid);
        if (!metadataStore.existsById(rid) || !gitStorageService.repositoryExists(rid)) {
            throw new ResourceNotFoundException("Repository not found: " + rid);
        }

        String localPeerId = p2pClient.getNodeInfo().peerId();
        List<GitRefInfo> localRefs = gitStorageService.listRefs(rid, localPeerId);
        if (localRefs.isEmpty()) {
            throw new InvalidRequestException("No local refs in refs/namespaces/" + localPeerId + "/ to announce");
        }

        Map<String, String> refMap = new LinkedHashMap<>();
        for (GitRefInfo ref : localRefs) {
            refMap.put(ref.refName(), ref.objectId());
        }

        SignedRefInventory inv = sigRefService.createAndSign(rid, localPeerId, refMap, p2pClient::signPayload);
        sigRefService.storeInRepo(rid, inv);
        String refsDigest = sigRefService.computeRefsDigest(inv);
        String sigRefJson = new String(sigRefService.serialize(inv), StandardCharsets.UTF_8);

        upsertPeerRecord(rid, localPeerId, refsDigest, sigRefJson);
        p2pClient.publishRepositoryAnnouncement(rid, refsDigest);

        return new AnnounceResult(rid, localPeerId, refsDigest, refMap.size());
    }

    public SyncResult syncRepository(String rid, String targetPeerId) {
        repositoryIdService.validateRid(rid);

        List<String> targets;
        if (targetPeerId != null && !targetPeerId.isBlank()) {
            repositoryIdService.validatePeerId(targetPeerId.trim());
            targets = List.of(targetPeerId.trim());
        } else {
            List<String> connected = p2pClient.getNodeInfo().connectedPeers();
            if (connected.isEmpty()) {
                throw new InvalidRequestException("No connected peers available for sync");
            }
            targets = connected;
        }

        List<String> syncedPeers = new ArrayList<>();
        int totalRefsUpdated = 0;

        for (String peerId : targets) {
            int updated = syncFromPeer(rid, peerId);
            syncedPeers.add(peerId);
            totalRefsUpdated += updated;
        }

        return new SyncResult(rid, syncedPeers, totalRefsUpdated);
    }

    private int syncFromPeer(String rid, String remotePeerId) {
        ensureLocalRepository(rid, remotePeerId);

        List<String> haveOids = gitStorageService.listRefs(rid, remotePeerId)
                .stream()
                .map(GitRefInfo::objectId)
                .distinct()
                .toList();

        try (P2PClient.FetchedPackFile fetched = p2pClient.fetchGitPackStream(remotePeerId, rid, List.of(), haveOids)) {
            SignedRefInventory remoteInv = sigRefService.deserialize(fetched.sigrefJson());

            Optional<SignedRefInventory> previousInv = sigRefService.loadFromRepo(rid, remotePeerId);
            sigRefService.verify(remoteInv, rid, remotePeerId, previousInv);

            if (fetched.packfile() != null && Files.exists(fetched.packfile()) && Files.size(fetched.packfile()) > 0) {
                try (InputStream in = new BufferedInputStream(Files.newInputStream(fetched.packfile()))) {
                    gitPackService.importPack(rid, in);
                }
            }

            gitPackService.verifyObjectsExist(rid, remoteInv.refs().values());
            verifyFastForwardBranches(rid, remotePeerId, remoteInv.refs());

            for (Map.Entry<String, String> entry : remoteInv.refs().entrySet()) {
                gitStorageService.updateNamespacedRef(rid, remotePeerId, entry.getKey(), entry.getValue());
            }

            sigRefService.storeInRepo(rid, remoteInv);
            String refsDigest = sigRefService.computeRefsDigest(remoteInv);
            String sigRefJson = new String(sigRefService.serialize(remoteInv), StandardCharsets.UTF_8);
            upsertPeerRecord(rid, remotePeerId, refsDigest, sigRefJson);

            return remoteInv.refs().size();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read streamed packfile for RID: " + rid, e);
        }
    }

    private synchronized void ensureLocalRepository(String rid, String remotePeerId) {
        if (!gitStorageService.repositoryExists(rid)) {
            gitStorageService.initBareRepository(rid);
        }
        if (!metadataStore.existsById(rid)) {
            OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
            RepositoryIdentityDocument placeholder = new RepositoryIdentityDocument(
                    RepositoryIdentityDocument.CURRENT_VERSION,
                    remotePeerId,
                    "replicated-" + rid.substring(0, 8),
                    "0000000000000000"
            );
            String docJson = repositoryIdService.canonicalizeAsString(placeholder);
            RepositoryEntity entity = new RepositoryEntity(
                    rid,
                    placeholder.name(),
                    "Replicated from peer " + remotePeerId,
                    remotePeerId,
                    docJson,
                    now,
                    now
            );
            metadataStore.save(entity);
        }
    }

    private void upsertPeerRecord(String rid, String peerId, String refsDigest, String sigRefJson) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        RepositoryPeerEntity record = peerStore.findByRidAndPeerId(rid, peerId)
                .map(existing -> {
                    existing.updateSync(refsDigest, sigRefJson, now);
                    return existing;
                })
                .orElseGet(() -> new RepositoryPeerEntity(
                        UUID.randomUUID(),
                        rid,
                        peerId,
                        refsDigest,
                        sigRefJson,
                        now
                ));
        peerStore.save(record);
    }

    private void verifyFastForwardBranches(String rid, String remotePeerId, Map<String, String> incomingRefs)
            throws IOException {
        boolean allowForcePush = metadataStore.findById(rid)
                .map(RepositoryEntity::isAllowForcePush)
                .orElse(false);
        if (allowForcePush) {
            return;
        }

        Path repoPath = gitStorageService.resolveSafeRepoPath(rid);
        try (Repository repo = new FileRepositoryBuilder()
                .setGitDir(repoPath.toFile())
                .setBare()
                .setMustExist(true)
                .build();
             RevWalk rw = new RevWalk(repo)) {
            for (Map.Entry<String, String> entry : incomingRefs.entrySet()) {
                String refName = entry.getKey();
                if (!refName.startsWith("refs/heads/")) {
                    continue;
                }
                String namespacedRef = "refs/namespaces/" + remotePeerId + "/" + refName;
                Ref existing = repo.exactRef(namespacedRef);
                if (existing == null || existing.getObjectId() == null) {
                    continue;
                }
                ObjectId oldId = existing.getObjectId();
                ObjectId newId = ObjectId.fromString(entry.getValue());
                if (oldId.equals(newId)) {
                    continue;
                }
                RevCommit oldCommit = rw.parseCommit(oldId);
                RevCommit newCommit = rw.parseCommit(newId);
                if (!rw.isMergedInto(oldCommit, newCommit)) {
                    throw new InvalidRequestException(
                            "Rejected non-fast-forward update for " + refName + " from peer " + remotePeerId);
                }
            }
        }
    }
}
