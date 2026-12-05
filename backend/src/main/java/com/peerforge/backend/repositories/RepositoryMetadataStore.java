package com.peerforge.backend.repositories;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface RepositoryMetadataStore extends JpaRepository<RepositoryEntity, String> {
    List<RepositoryEntity> findAllByOrderByCreatedAtDesc();

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM RepositoryEntity r WHERE r.rid = :rid")
    Optional<RepositoryEntity> findByRidForUpdate(@Param("rid") String rid);
}
