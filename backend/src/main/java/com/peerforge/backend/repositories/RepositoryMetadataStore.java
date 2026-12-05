package com.peerforge.backend.repositories;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface RepositoryMetadataStore extends JpaRepository<RepositoryEntity, String> {
    List<RepositoryEntity> findAllByOrderByCreatedAtDesc();
}
