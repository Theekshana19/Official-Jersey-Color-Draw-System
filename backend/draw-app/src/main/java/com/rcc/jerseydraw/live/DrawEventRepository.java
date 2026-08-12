package com.rcc.jerseydraw.live;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.util.List;

/**
 * Append-only, like the audit log: only {@code save} and reads are declared, so no caller can reach a
 * delete that the database trigger would reject anyway.
 */
public interface DrawEventRepository extends Repository<DrawEventEntity, Long> {

    DrawEventEntity save(DrawEventEntity event);

    List<DrawEventEntity> findByDrawIdOrderBySequenceNumberAsc(Long drawId);

    List<DrawEventEntity> findByDrawIdAndSequenceNumberGreaterThanOrderBySequenceNumberAsc(
            Long drawId, long sequenceNumber);

    /**
     * Claims the next sequence number for a draw.
     *
     * A single-statement increment on one row, so concurrent commands serialise on that row's lock rather
     * than racing to read-then-write. Two simultaneous reveals therefore get 104 and 105 in some order, never
     * 104 twice — which matters because a duplicated sequence number would make every client's gap detector
     * unreliable for the rest of the ceremony.
     *
     * `flushAutomatically` pushes pending entity changes first; `clearAutomatically` stops Hibernate serving
     * the pre-increment value from its first-level cache afterwards.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update DrawEntity d set d.liveEventSequence = d.liveEventSequence + 1 where d.id = :drawId")
    int incrementSequence(@Param("drawId") Long drawId);

    @Query("select d.liveEventSequence from DrawEntity d where d.id = :drawId")
    Long currentSequence(@Param("drawId") Long drawId);
}
