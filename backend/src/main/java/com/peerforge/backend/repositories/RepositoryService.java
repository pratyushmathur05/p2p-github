package com.peerforge.backend.repositories;

import com.peerforge.backend.common.ResourceConflictException;
import com.peerforge.backend.common.ResourceNotFoundException;
import com.peerforge.backend.git.GitRefInfo;
import com.peerforge.backend.git.GitStorageService;
import com.peerforge.backend.repositories.identity.RepositoryIdService;
import com.peerforge.backend.repositories.identity.RepositoryIdentityDocument;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

@Service
public class RepositoryService {

    private final RepositoryIdService repositoryIdService;
    private final GitStorageService gitStorageService;
    private final RepositoryMetadataStore metadataStore;

    public RepositoryService(
            RepositoryIdService repositoryIdService,
            GitStorageService gitStorageService,
            RepositoryMetadataStore metadataStore
    ) {
        this.repositoryIdService = repositoryIdService;
        this.gitStorageService = gitStorageService;
        this.metadataStore = metadataStore;
    }

    public RepositoryResponse createRepository(CreateRepositoryRequest request) {
        return createRepository(request, null);
    }

    public RepositoryResponse createRepository(CreateRepositoryRequest request, String ownerUsername) {
        String nonce = (request.nonce() == null || request.nonce().isBlank())
                ? repositoryIdService.generateNonce()
                : request.nonce().trim();

        RepositoryIdentityDocument doc = new RepositoryIdentityDocument(
                RepositoryIdentityDocument.CURRENT_VERSION,
                request.creatorPeerId().trim(),
                request.name().trim(),
                nonce
        );

        String rid = repositoryIdService.deriveRid(doc);
        String canonicalJson = repositoryIdService.canonicalizeAsString(doc);

        if (metadataStore.existsById(rid)) {
            throw new ResourceConflictException("Repository already exists with RID: " + rid);
        }

        gitStorageService.initBareRepository(rid);
        try {
            OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
            String normalizedOwner = (ownerUsername != null && !ownerUsername.isBlank()) ? ownerUsername.trim() : null;
            RepositoryEntity entity = new RepositoryEntity(
                    rid,
                    doc.name(),
                    request.description(),
                    doc.creatorPeerId(),
                    normalizedOwner,
                    canonicalJson,
                    now,
                    now
            );
            RepositoryEntity saved = metadataStore.save(entity);
            return RepositoryResponse.fromEntity(saved);
        } catch (RuntimeException ex) {
            // Roll back bare Git repository on disk if metadata persistence fails.
            gitStorageService.deleteRepository(rid);
            throw ex;
        }
    }

    public List<RepositoryResponse> listRepositories() {
        return metadataStore.findAllByOrderByCreatedAtDesc()
                .stream()
                .map(RepositoryResponse::fromEntity)
                .toList();
    }

    public RepositoryResponse getRepository(String rid) {
        repositoryIdService.validateRid(rid);
        RepositoryEntity entity = metadataStore.findById(rid)
                .orElseThrow(() -> new ResourceNotFoundException("Repository not found: " + rid));
        return RepositoryResponse.fromEntity(entity);
    }

    public List<GitRefInfo> listRepositoryRefs(String rid, String peerId) {
        repositoryIdService.validateRid(rid);
        if (!metadataStore.existsById(rid)) {
            throw new ResourceNotFoundException("Repository not found: " + rid);
        }
        return gitStorageService.listRefs(rid, peerId);
    }

    public void assertOwnerOrAdmin(String rid, Authentication authentication) {
        repositoryIdService.validateRid(rid);
        RepositoryEntity entity = metadataStore.findById(rid)
                .orElseThrow(() -> new ResourceNotFoundException("Repository not found: " + rid));
        String owner = entity.getOwnerUsername();
        if (owner == null || owner.isBlank()) {
            return;
        }
        if (authentication == null || !authentication.isAuthenticated()) {
            throw new AccessDeniedException("Only repository owner '" + owner + "' or ADMIN may perform this operation");
        }
        boolean isOwner = owner.equals(authentication.getName());
        boolean isAdmin = authentication.getAuthorities().stream()
                .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
        if (!isOwner && !isAdmin) {
            throw new AccessDeniedException("Only repository owner '" + owner + "' or ADMIN may perform this operation");
        }
    }
}
