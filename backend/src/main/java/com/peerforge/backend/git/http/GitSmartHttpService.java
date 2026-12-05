package com.peerforge.backend.git.http;

import com.peerforge.backend.common.InvalidRequestException;
import com.peerforge.backend.common.ResourceNotFoundException;
import com.peerforge.backend.git.GitStorageService;
import com.peerforge.backend.p2p.P2PClient;
import com.peerforge.backend.p2p.P2PProperties;
import com.peerforge.backend.repositories.ReplicationService;
import com.peerforge.backend.repositories.RepositoryService;
import com.peerforge.backend.repositories.identity.RepositoryIdService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectIdRef;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.SymbolicRef;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.transport.PacketLineOut;
import org.eclipse.jgit.transport.ReceiveCommand;
import org.eclipse.jgit.transport.ReceivePack;
import org.eclipse.jgit.transport.RefAdvertiser;
import org.eclipse.jgit.transport.RefFilter;
import org.eclipse.jgit.transport.UploadPack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

@Service
public class GitSmartHttpService {

    private static final Logger log = LoggerFactory.getLogger(GitSmartHttpService.class);

    public static final String SERVICE_UPLOAD_PACK = "git-upload-pack";
    public static final String SERVICE_RECEIVE_PACK = "git-receive-pack";
    private static final String NAMESPACES_PREFIX = "refs/namespaces/";

    private final RepositoryIdService repositoryIdService;
    private final GitStorageService gitStorageService;
    private final RepositoryService repositoryService;
    private final ReplicationService replicationService;
    private final P2PClient p2pClient;
    private final P2PProperties p2pProperties;
    private final GitHttpProperties gitHttpProperties;

    public GitSmartHttpService(
            RepositoryIdService repositoryIdService,
            GitStorageService gitStorageService,
            RepositoryService repositoryService,
            ReplicationService replicationService,
            P2PClient p2pClient,
            P2PProperties p2pProperties,
            GitHttpProperties gitHttpProperties
    ) {
        this.repositoryIdService = repositoryIdService;
        this.gitStorageService = gitStorageService;
        this.repositoryService = repositoryService;
        this.replicationService = replicationService;
        this.p2pClient = p2pClient;
        this.p2pProperties = p2pProperties;
        this.gitHttpProperties = gitHttpProperties;
    }

    public void advertiseRefs(
            String rid,
            String service,
            String peerId,
            HttpServletRequest request,
            HttpServletResponse response
    ) throws IOException {
        Path repoPath = validateAndResolveRepo(rid);
        if (!SERVICE_UPLOAD_PACK.equals(service) && !SERVICE_RECEIVE_PACK.equals(service)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Unsupported Git service: " + service);
        }
        if (SERVICE_RECEIVE_PACK.equals(service)) {
            repositoryService.assertCanPushOrSync(rid, SecurityContextHolder.getContext().getAuthentication());
        }
        if (peerId != null && !peerId.isBlank()) {
            repositoryIdService.validatePeerId(peerId);
        }

        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType("application/x-" + service + "-advertisement");
        disableCaching(response);

        try (Repository repo = openBareRepository(repoPath);
             OutputStream out = openResponseStream(request, response)) {
            PacketLineOut pckOut = new PacketLineOut(out);
            pckOut.writeString("# service=" + service + "\n");
            pckOut.end();

            if (SERVICE_UPLOAD_PACK.equals(service)) {
                UploadPack up = new UploadPack(repo);
                up.setBiDirectionalPipe(false);
                up.setRefFilter(buildUploadRefFilter(peerId));
                up.sendAdvertisedRefs(new RefAdvertiser.PacketLineOutRefAdvertiser(pckOut));
            } else {
                ReceivePack rp = new ReceivePack(repo);
                rp.setBiDirectionalPipe(false);
                rp.setRefFilter(standardHeadsAndTagsFilter());
                rp.sendAdvertisedRefs(new RefAdvertiser.PacketLineOutRefAdvertiser(pckOut));
            }
            out.flush();
        }
    }

    public void uploadPack(
            String rid,
            String peerId,
            HttpServletRequest request,
            HttpServletResponse response
    ) throws IOException {
        Path repoPath = validateAndResolveRepo(rid);
        if (peerId != null && !peerId.isBlank()) {
            repositoryIdService.validatePeerId(peerId);
        }

        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType("application/x-" + SERVICE_UPLOAD_PACK + "-result");
        disableCaching(response);

        try (Repository repo = openBareRepository(repoPath);
             InputStream in = openRequestStream(request);
             OutputStream out = openResponseStream(request, response)) {
            UploadPack up = new UploadPack(repo);
            up.setBiDirectionalPipe(false);
            up.setRefFilter(buildUploadRefFilter(peerId));
            up.upload(in, out, null);
            out.flush();
        }
    }

    public void receivePack(
            String rid,
            HttpServletRequest request,
            HttpServletResponse response
    ) throws IOException {
        Path repoPath = validateAndResolveRepo(rid);
        repositoryService.assertCanPushOrSync(rid, SecurityContextHolder.getContext().getAuthentication());
        boolean allowForcePush = repositoryService.isAllowForcePush(rid);

        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType("application/x-" + SERVICE_RECEIVE_PACK + "-result");
        disableCaching(response);

        try (Repository repo = openBareRepository(repoPath);
             InputStream in = openRequestStream(request);
             OutputStream out = openResponseStream(request, response)) {
            ReceivePack rp = new ReceivePack(repo);
            rp.setBiDirectionalPipe(false);
            rp.setAllowNonFastForwards(allowForcePush);
            rp.setAllowDeletes(allowForcePush);
            rp.setRefFilter(standardHeadsAndTagsFilter());
            rp.setPostReceiveHook((receivePack, commands) -> handlePostReceive(rid, commands));
            rp.receive(in, out, null);
            out.flush();
        }
    }

    private void handlePostReceive(String rid, Collection<ReceiveCommand> commands) {
        boolean anyApplied = commands.stream().anyMatch(c -> c.getResult() == ReceiveCommand.Result.OK);
        if (!anyApplied) {
            return;
        }

        String localPeerId = resolveLocalPeerId();
        if (localPeerId != null && !localPeerId.isBlank()) {
            for (ReceiveCommand cmd : commands) {
                if (cmd.getResult() != ReceiveCommand.Result.OK) {
                    continue;
                }
                String refName = cmd.getRefName();
                if ((refName.startsWith("refs/heads/") || refName.startsWith("refs/tags/"))
                        && cmd.getNewId() != null
                        && !ObjectId.zeroId().equals(cmd.getNewId())) {
                    try {
                        gitStorageService.updateNamespacedRef(rid, localPeerId, refName, cmd.getNewId().getName());
                    } catch (Exception e) {
                        log.warn("Failed to mirror ref {} to namespace {} for RID {}: {}",
                                refName, localPeerId, rid, e.getMessage());
                    }
                }
            }
        }

        if (p2pProperties.isEnabled() && gitHttpProperties.isAutoAnnounceOnPush()) {
            try {
                replicationService.announceRepository(rid);
            } catch (Exception e) {
                log.warn("Post-push P2P announcement failed for RID {}: {}", rid, e.getMessage());
            }
        }
    }

    private String resolveLocalPeerId() {
        if (p2pProperties.isEnabled()) {
            try {
                String peerId = p2pClient.getNodeInfo().peerId();
                if (peerId != null && !peerId.isBlank()) {
                    return peerId;
                }
            } catch (Exception e) {
                log.warn("Unable to query local Peer ID from P2P node: {}", e.getMessage());
            }
        }
        String fallback = gitHttpProperties.getDefaultLocalPeerId();
        if (fallback != null && !fallback.isBlank()) {
            repositoryIdService.validatePeerId(fallback.trim());
            return fallback.trim();
        }
        return null;
    }

    private RefFilter buildUploadRefFilter(String peerId) {
        if (peerId != null && !peerId.isBlank()) {
            String prefix = NAMESPACES_PREFIX + peerId.trim() + "/";
            return refs -> extractNamespaceRefs(refs, prefix);
        }

        return refs -> {
            Map<String, Ref> standard = new LinkedHashMap<>();
            for (Map.Entry<String, Ref> entry : refs.entrySet()) {
                String name = entry.getKey();
                if ("HEAD".equals(name) || name.startsWith("refs/heads/") || name.startsWith("refs/tags/")) {
                    standard.put(name, entry.getValue());
                }
            }
            if (!standard.isEmpty()) {
                return standard;
            }

            // Fallback: if repo only has peer-namespaced refs (e.g., replicated repo), serve local or first peer namespace.
            String localPeerId = resolveLocalPeerId();
            if (localPeerId != null) {
                Map<String, Ref> localNs = extractNamespaceRefs(refs, NAMESPACES_PREFIX + localPeerId + "/");
                if (!localNs.isEmpty()) {
                    return localNs;
                }
            }
            for (String key : refs.keySet()) {
                if (key.startsWith(NAMESPACES_PREFIX)) {
                    String rest = key.substring(NAMESPACES_PREFIX.length());
                    int slash = rest.indexOf('/');
                    if (slash > 0) {
                        return extractNamespaceRefs(refs, NAMESPACES_PREFIX + rest.substring(0, slash + 1));
                    }
                }
            }
            return standard;
        };
    }

    private static RefFilter standardHeadsAndTagsFilter() {
        return refs -> {
            Map<String, Ref> filtered = new LinkedHashMap<>();
            for (Map.Entry<String, Ref> entry : refs.entrySet()) {
                String name = entry.getKey();
                if ("HEAD".equals(name) || name.startsWith("refs/heads/") || name.startsWith("refs/tags/")) {
                    filtered.put(name, entry.getValue());
                }
            }
            return filtered;
        };
    }

    private static Map<String, Ref> extractNamespaceRefs(Map<String, Ref> refs, String prefix) {
        Map<String, Ref> mapped = new LinkedHashMap<>();
        for (Map.Entry<String, Ref> entry : refs.entrySet()) {
            String full = entry.getKey();
            if (!full.startsWith(prefix)) {
                continue;
            }
            String stripped = full.substring(prefix.length());
            Ref orig = entry.getValue();
            if (orig.getObjectId() == null) {
                continue;
            }
            Ref exposed = orig.getPeeledObjectId() != null
                    ? new ObjectIdRef.PeeledTag(orig.getStorage(), stripped, orig.getObjectId(), orig.getPeeledObjectId())
                    : new ObjectIdRef.PeeledNonTag(orig.getStorage(), stripped, orig.getObjectId());
            mapped.put(stripped, exposed);
        }
        Ref mainRef = mapped.get("refs/heads/main");
        if (mainRef == null && !mapped.isEmpty()) {
            mainRef = mapped.values().iterator().next();
        }
        if (mainRef != null) {
            mapped.putIfAbsent("HEAD", new SymbolicRef("HEAD", mainRef));
        }
        return mapped;
    }

    private Path validateAndResolveRepo(String rid) {
        repositoryIdService.validateRid(rid);
        if (!gitStorageService.repositoryExists(rid)) {
            throw new ResourceNotFoundException("Repository not found: " + rid);
        }
        return gitStorageService.resolveSafeRepoPath(rid);
    }

    private static Repository openBareRepository(Path repoPath) throws IOException {
        return new FileRepositoryBuilder()
                .setGitDir(repoPath.toFile())
                .setBare()
                .setMustExist(true)
                .build();
    }

    private static InputStream openRequestStream(HttpServletRequest request) throws IOException {
        InputStream raw = request.getInputStream();
        String encoding = request.getHeader(HttpHeaders.CONTENT_ENCODING);
        if (encoding != null && encoding.equalsIgnoreCase("gzip")) {
            return new GZIPInputStream(raw);
        }
        return raw;
    }

    private static OutputStream openResponseStream(HttpServletRequest request, HttpServletResponse response) throws IOException {
        String acceptEncoding = request.getHeader(HttpHeaders.ACCEPT_ENCODING);
        if (acceptEncoding != null && acceptEncoding.toLowerCase().contains("gzip")) {
            response.setHeader(HttpHeaders.CONTENT_ENCODING, "gzip");
            return new GZIPOutputStream(response.getOutputStream());
        }
        return response.getOutputStream();
    }

    private static void disableCaching(HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-cache, max-age=0, must-revalidate");
        response.setHeader(HttpHeaders.PRAGMA, "no-cache");
        response.setDateHeader(HttpHeaders.EXPIRES, 0);
    }
}
