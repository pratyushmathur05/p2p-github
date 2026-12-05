package com.peerforge.backend.repositories;

import com.peerforge.backend.common.InvalidRequestException;
import com.peerforge.backend.common.ResourceConflictException;
import com.peerforge.backend.common.ResourceNotFoundException;
import com.peerforge.backend.git.GitRefInfo;
import com.peerforge.backend.git.GitStorageService;
import com.peerforge.backend.repositories.identity.RepositoryIdService;
import com.peerforge.backend.repositories.identity.RepositoryIdentityDocument;
import com.peerforge.backend.security.UserStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

@Service
public class RepositoryService {

    public static final String ROLE_COLLABORATOR = "COLLABORATOR";

    private final RepositoryIdService repositoryIdService;
    private final GitStorageService gitStorageService;
    private final RepositoryMetadataStore metadataStore;
    private final RepositoryCollaboratorStore collaboratorStore;
    private final UserStore userStore;

    public RepositoryService(
            RepositoryIdService repositoryIdService,
            GitStorageService gitStorageService,
            RepositoryMetadataStore metadataStore
    ) {
        this(repositoryIdService, gitStorageService, metadataStore, null, null);
    }

    @Autowired
    public RepositoryService(
            RepositoryIdService repositoryIdService,
            GitStorageService gitStorageService,
            RepositoryMetadataStore metadataStore,
            RepositoryCollaboratorStore collaboratorStore,
            UserStore userStore
    ) {
        this.repositoryIdService = repositoryIdService;
        this.gitStorageService = gitStorageService;
        this.metadataStore = metadataStore;
        this.collaboratorStore = collaboratorStore;
        this.userStore = userStore;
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
        RepositoryEntity entity = requireRepositoryEntity(rid);
        String owner = entity.getOwnerUsername();
        if (owner == null || owner.isBlank()) {
            return;
        }
        if (authentication == null || !authentication.isAuthenticated()) {
            throw new AccessDeniedException("Only repository owner '" + owner + "' or ADMIN may perform this operation");
        }
        boolean isOwner = owner.equals(authentication.getName());
        boolean isAdmin = hasAdminRole(authentication);
        if (!isOwner && !isAdmin) {
            throw new AccessDeniedException("Only repository owner '" + owner + "' or ADMIN may perform this operation");
        }
    }

    public void assertCanPushOrSync(String rid, Authentication authentication) {
        RepositoryEntity entity = requireRepositoryEntity(rid);
        String owner = entity.getOwnerUsername();
        if (owner == null || owner.isBlank()) {
            return;
        }
        if (authentication == null || !authentication.isAuthenticated()) {
            throw new AccessDeniedException("Only repository owner, collaborator, or ADMIN may perform this operation");
        }
        String username = authentication.getName();
        boolean isOwner = owner.equals(username);
        boolean isAdmin = hasAdminRole(authentication);
        boolean isCollaborator = collaboratorStore != null && collaboratorStore.existsByRidAndUsername(rid, username);
        if (!isOwner && !isAdmin && !isCollaborator) {
            throw new AccessDeniedException("Only repository owner, collaborator, or ADMIN may perform this operation");
        }
    }

    public boolean isAllowForcePush(String rid) {
        repositoryIdService.validateRid(rid);
        return metadataStore.findById(rid)
                .map(RepositoryEntity::isAllowForcePush)
                .orElse(false);
    }

    public List<RepositoryPolicyDtos.CollaboratorResponse> listCollaborators(String rid) {
        requireRepositoryEntity(rid);
        return collaboratorStore.findByRidOrderByCreatedAtAsc(rid)
                .stream()
                .map(RepositoryPolicyDtos.CollaboratorResponse::fromEntity)
                .toList();
    }

    @Transactional
    public RepositoryPolicyDtos.CollaboratorResponse addCollaborator(
            String rid,
            String rawUsername,
            Authentication authentication
    ) {
        RepositoryEntity repo = requireRepositoryEntity(rid);
        assertOwnerOrAdmin(rid, authentication);

        String targetUsername = rawUsername != null ? rawUsername.trim() : "";
        if (targetUsername.isEmpty()) {
            throw new InvalidRequestException("Collaborator username must not be blank");
        }
        if (repo.getOwnerUsername() != null && repo.getOwnerUsername().equals(targetUsername)) {
            throw new InvalidRequestException("Repository owner cannot be added as a collaborator");
        }
        if (userStore == null || !userStore.existsByUsername(targetUsername)) {
            throw new ResourceNotFoundException("User not found: " + targetUsername);
        }
        if (collaboratorStore.existsByRidAndUsername(rid, targetUsername)) {
            throw new ResourceConflictException("User is already a collaborator: " + targetUsername);
        }

        String addedBy = authentication != null ? authentication.getName() : "system";
        RepositoryCollaboratorEntity saved = collaboratorStore.save(new RepositoryCollaboratorEntity(
                UUID.randomUUID(),
                rid,
                targetUsername,
                ROLE_COLLABORATOR,
                addedBy,
                OffsetDateTime.now(ZoneOffset.UTC)
        ));
        return RepositoryPolicyDtos.CollaboratorResponse.fromEntity(saved);
    }

    @Transactional
    public void removeCollaborator(String rid, String rawUsername, Authentication authentication) {
        requireRepositoryEntity(rid);
        assertOwnerOrAdmin(rid, authentication);

        String targetUsername = rawUsername != null ? rawUsername.trim() : "";
        RepositoryCollaboratorEntity existing = collaboratorStore.findByRidAndUsername(rid, targetUsername)
                .orElseThrow(() -> new ResourceNotFoundException("Collaborator not found: " + targetUsername));
        collaboratorStore.delete(existing);
    }

    @Transactional
    public RepositoryPolicyDtos.RepositorySettingsResponse updateSettings(
            String rid,
            boolean allowForcePush,
            Authentication authentication
    ) {
        RepositoryEntity entity = requireRepositoryEntity(rid);
        assertOwnerOrAdmin(rid, authentication);
        entity.setAllowForcePush(allowForcePush);
        RepositoryEntity saved = metadataStore.save(entity);
        return new RepositoryPolicyDtos.RepositorySettingsResponse(saved.getRid(), saved.isAllowForcePush());
    }

    private RepositoryEntity requireRepositoryEntity(String rid) {
        repositoryIdService.validateRid(rid);
        return metadataStore.findById(rid)
                .orElseThrow(() -> new ResourceNotFoundException("Repository not found: " + rid));
    }

    private static boolean hasAdminRole(Authentication authentication) {
        return authentication.getAuthorities().stream()
                .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
    }
}
