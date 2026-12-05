package com.peerforge.backend.repositories;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RepositoryPeerStore extends JpaRepository<RepositoryPeerEntity, UUID> {
    Optional<RepositoryPeerEntity> findByRidAndPeerId(String rid, String peerId);
    List<RepositoryPeerEntity> findByRid(String rid);
}
