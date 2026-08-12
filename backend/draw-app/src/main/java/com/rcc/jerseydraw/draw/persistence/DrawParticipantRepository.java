package com.rcc.jerseydraw.draw.persistence;

import com.rcc.jerseydraw.draw.domain.RevealStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface DrawParticipantRepository extends JpaRepository<DrawParticipantEntity, Long> {

    List<DrawParticipantEntity> findByDrawId(Long drawId);

    Optional<DrawParticipantEntity> findByDrawIdAndBatchId(Long drawId, Long batchId);

    long countByDrawIdAndRevealStatus(Long drawId, RevealStatus revealStatus);

    /**
     * Reads a participant under a pessimistic write lock so that a double-tapped SPIN, or a retried
     * HTTP request arriving on two threads, cannot both see UNREVEALED and both write a first reveal.
     * The second waits, sees REVEALING, and returns the same answer.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from DrawParticipantEntity p where p.drawId = :drawId and p.batchId = :batchId")
    Optional<DrawParticipantEntity> findForUpdate(@Param("drawId") Long drawId,
                                                  @Param("batchId") Long batchId);
}
