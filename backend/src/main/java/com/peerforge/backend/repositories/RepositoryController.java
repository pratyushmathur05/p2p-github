package com.peerforge.backend.repositories;

import com.peerforge.backend.git.GitRefInfo;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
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

    public RepositoryController(
            RepositoryService repositoryService,
            ReplicationService replicationService
    ) {
        this.repositoryService = repositoryService;
        this.replicationService = replicationService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public RepositoryResponse createRepository(@Valid @RequestBody CreateRepositoryRequest request) {
        return repositoryService.createRepository(request);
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
    public ReplicationService.AnnounceResult announceRepository(@PathVariable String rid) {
        return replicationService.announceRepository(rid);
    }

    @PostMapping("/{rid}/sync")
    public ReplicationService.SyncResult syncRepository(
            @PathVariable String rid,
            @RequestParam(required = false) String peerId
    ) {
        return replicationService.syncRepository(rid, peerId);
    }
}
