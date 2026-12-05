package com.peerforge.backend.repositories;

import com.peerforge.backend.git.GitRefInfo;
import com.peerforge.backend.git.browse.BlobContentInfo;
import com.peerforge.backend.git.browse.CommitInfo;
import com.peerforge.backend.git.browse.GitBrowseService;
import com.peerforge.backend.git.browse.RepositoryPeerInfo;
import com.peerforge.backend.git.browse.TreeEntryInfo;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/repositories")
public class RepositoryController {

    private final RepositoryService repositoryService;
    private final ReplicationService replicationService;
    private final GitBrowseService gitBrowseService;

    public RepositoryController(
            RepositoryService repositoryService,
            ReplicationService replicationService,
            GitBrowseService gitBrowseService
    ) {
        this.repositoryService = repositoryService;
        this.replicationService = replicationService;
        this.gitBrowseService = gitBrowseService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public RepositoryResponse createRepository(
            @Valid @RequestBody CreateRepositoryRequest request,
            Authentication authentication
    ) {
        String owner = authentication != null ? authentication.getName() : null;
        return repositoryService.createRepository(request, owner);
    }

    @GetMapping
    public List<RepositoryResponse> listRepositories() {
        return repositoryService.listRepositories();
    }

    @GetMapping("/{rid}")
    public RepositoryResponse getRepository(@PathVariable String rid) {
        return repositoryService.getRepository(rid);
    }

    @GetMapping("/{rid}/refs")
    public List<GitRefInfo> listRepositoryRefs(
            @PathVariable String rid,
            @RequestParam(required = false) String peerId
    ) {
        return repositoryService.listRepositoryRefs(rid, peerId);
    }

    @PostMapping("/{rid}/announce")
    public ReplicationService.AnnounceResult announceRepository(
            @PathVariable String rid,
            Authentication authentication
    ) {
        repositoryService.assertCanPushOrSync(rid, authentication);
        return replicationService.announceRepository(rid);
    }

    @PostMapping("/{rid}/sync")
    public ReplicationService.SyncResult syncRepository(
            @PathVariable String rid,
            @RequestParam(required = false) String peerId,
            Authentication authentication
    ) {
        repositoryService.assertCanPushOrSync(rid, authentication);
        return replicationService.syncRepository(rid, peerId);
    }

    @GetMapping("/{rid}/collaborators")
    public List<RepositoryPolicyDtos.CollaboratorResponse> listCollaborators(@PathVariable String rid) {
        return repositoryService.listCollaborators(rid);
    }

    @PostMapping("/{rid}/collaborators")
    @ResponseStatus(HttpStatus.CREATED)
    public RepositoryPolicyDtos.CollaboratorResponse addCollaborator(
            @PathVariable String rid,
            @Valid @RequestBody RepositoryPolicyDtos.AddCollaboratorRequest request,
            Authentication authentication
    ) {
        return repositoryService.addCollaborator(rid, request.username(), authentication);
    }

    @DeleteMapping("/{rid}/collaborators/{username}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeCollaborator(
            @PathVariable String rid,
            @PathVariable String username,
            Authentication authentication
    ) {
        repositoryService.removeCollaborator(rid, username, authentication);
    }

    @PatchMapping("/{rid}/settings")
    public RepositoryPolicyDtos.RepositorySettingsResponse updateSettings(
            @PathVariable String rid,
            @Valid @RequestBody RepositoryPolicyDtos.RepositorySettingsRequest request,
            Authentication authentication
    ) {
        return repositoryService.updateSettings(rid, request.allowForcePush(), authentication);
    }

    @GetMapping("/{rid}/commits")
    public List<CommitInfo> listCommits(
            @PathVariable String rid,
            @RequestParam(required = false) String ref,
            @RequestParam(required = false) String peerId,
            @RequestParam(defaultValue = "20") int limit,
            @RequestParam(defaultValue = "0") int offset
    ) {
        return gitBrowseService.listCommits(rid, ref, peerId, limit, offset);
    }

    @GetMapping("/{rid}/tree")
    public List<TreeEntryInfo> listTree(
            @PathVariable String rid,
            @RequestParam(required = false) String ref,
            @RequestParam(required = false) String peerId,
            @RequestParam(defaultValue = "") String path
    ) {
        return gitBrowseService.listTree(rid, ref, peerId, path);
    }

    @GetMapping("/{rid}/blob")
    public BlobContentInfo getBlob(
            @PathVariable String rid,
            @RequestParam(required = false) String ref,
            @RequestParam(required = false) String peerId,
            @RequestParam String path
    ) {
        return gitBrowseService.getBlob(rid, ref, peerId, path);
    }

    @GetMapping("/{rid}/peers")
    public List<RepositoryPeerInfo> listPeers(@PathVariable String rid) {
        return gitBrowseService.listPeers(rid);
    }
}
