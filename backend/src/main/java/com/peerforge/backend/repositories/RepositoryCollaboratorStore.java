package com.peerforge.backend.repositories;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RepositoryCollaboratorStore extends JpaRepository<RepositoryCollaboratorEntity, UUID> {

    List<RepositoryCollaboratorEntity> findByRidOrderByCreatedAtAsc(String rid);

    Optional<RepositoryCollaboratorEntity> findByRidAndUsername(String rid, String username);

    boolean existsByRidAndUsername(String rid, String username);
}
