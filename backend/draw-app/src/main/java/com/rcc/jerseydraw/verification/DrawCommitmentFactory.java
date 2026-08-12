package com.rcc.jerseydraw.verification;

import com.rcc.draw.draw.domain.allocation.Allocation;
import com.rcc.draw.verification.CommitmentDocument;
import com.rcc.jerseydraw.draw.persistence.DrawAllocationEntity;
import com.rcc.jerseydraw.draw.persistence.DrawEntity;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Builds the canonical commitment document from persisted rows.
 *
 * There is one of these, used both at lock time and at verification time, so the document that gets
 * hashed and the document that gets re-hashed later are assembled by the same code from the same
 * fields. If verification built its own version, the two could drift and every published hash would
 * quietly become unverifiable.
 *
 * The format itself is the frozen Phase 0 {@code RCC-COMMITMENT-V1} — this class does not define a
 * format, it only supplies the facts.
 */
@Component
public class DrawCommitmentFactory {

    public CommitmentDocument build(DrawEntity draw,
                                    List<Long> participatingBatchIds,
                                    List<Long> offeredColourIds,
                                    List<DrawAllocationEntity> allocations,
                                    String nonce) {
        List<Allocation> mapped = allocations.stream()
                .map(row -> new Allocation(row.getBatchId(), row.getColourId()))
                .toList();

        return new CommitmentDocument(
                draw.getDrawCode(),
                draw.getEventId(),
                draw.getLockedAt(),
                draw.getAlgorithmVersion(),
                participatingBatchIds,
                offeredColourIds,
                mapped,
                nonce);
    }

    /**
     * Variant used during the lock itself, before the entity has been updated with its own lock
     * fields — the caller has the timestamp, algorithm and nonce in hand and has not yet written them.
     */
    public CommitmentDocument buildForLock(String drawCode,
                                           Long eventId,
                                           java.time.Instant lockedAt,
                                           String algorithmVersion,
                                           List<Long> participatingBatchIds,
                                           List<Long> offeredColourIds,
                                           List<Allocation> allocations,
                                           String nonce) {
        return new CommitmentDocument(
                drawCode, eventId, lockedAt, algorithmVersion,
                participatingBatchIds, offeredColourIds, allocations, nonce);
    }
}
