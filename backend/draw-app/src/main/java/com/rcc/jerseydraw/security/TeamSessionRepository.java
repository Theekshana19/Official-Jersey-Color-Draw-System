package com.rcc.jerseydraw.security;

import org.springframework.data.repository.Repository;

import java.util.List;
import java.util.Optional;

/**
 * Token-hash lookup is the authorisation path. Listing active sessions for one draw is used only for
 * presence (link issued vs connected) on admin/public live screens — never to recover plaintext tokens.
 */
public interface TeamSessionRepository extends Repository<TeamSessionEntity, Long> {

    TeamSessionEntity save(TeamSessionEntity session);

    Optional<TeamSessionEntity> findByTokenHashAndActiveTrue(String tokenHash);

    Optional<TeamSessionEntity> findByDrawIdAndBatchId(Long drawId, Long batchId);

    List<TeamSessionEntity> findByDrawIdAndActiveTrue(Long drawId);
}
