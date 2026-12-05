package com.peerforge.backend.pulls;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PullRequestStore extends JpaRepository<PullRequestEntity, UUID> {

    List<PullRequestEntity> findByRidOrderByPrNumberDesc(String rid);

    List<PullRequestEntity> findByRidAndStatusOrderByPrNumberDesc(String rid, String status);

    Optional<PullRequestEntity> findByRidAndPrNumber(String rid, int prNumber);

    @Query("SELECT COALESCE(MAX(p.prNumber), 0) FROM PullRequestEntity p WHERE p.rid = :rid")
    int findMaxPrNumberByRid(@Param("rid") String rid);
}
