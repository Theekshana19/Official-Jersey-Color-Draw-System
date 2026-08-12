package com.rcc.draw.verification;

import com.rcc.draw.draw.domain.allocation.Allocation;
import com.rcc.draw.draw.domain.allocation.AllocationResult;
import com.rcc.draw.draw.domain.allocation.DrawAllocationEngine;
import com.rcc.draw.verification.VerificationService.VerificationOutcome;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end rehearsal of the ceremony's integrity story: lock, publish a hash, run the draw,
 * then prove at the end that nothing moved.
 */
class VerificationServiceTest {

    private final CommitmentService commitments = new CommitmentService();
    private final VerificationService verification = new VerificationService();

    private static final List<Long> BATCHES = LongStream.rangeClosed(1, 20).boxed().toList();
    private static final List<Long> COLOURS = LongStream.rangeClosed(101, 120).boxed().toList();

    private CommitmentDocument lock(List<Long> batches, List<Long> colours, String nonce) {
        AllocationResult result = new DrawAllocationEngine().allocate(batches, colours);
        return new CommitmentDocument("RCC-2026-001", 1L, Instant.now(),
                result.algorithmVersion(), batches, colours, result.allocations(), nonce);
    }

    @Test
    @DisplayName("A draw that was not tampered with verifies")
    void anUntouchedDrawVerifies() {
        CommitmentDocument document = lock(BATCHES, COLOURS, commitments.newNonce());
        String publishedHash = commitments.commit(document).hashHex();

        VerificationOutcome outcome = verification.verify(document, publishedHash);

        assertTrue(outcome.matches());
        assertEquals(publishedHash, outcome.computedHash());
        assertEquals(document.canonicalForm(), outcome.canonicalForm());
        assertTrue(outcome.summary().startsWith("VERIFIED"));
    }

    @Test
    @DisplayName("Swapping two batches' colours after lock is detected")
    void aPostLockSwapIsDetected() {
        String nonce = commitments.newNonce();
        CommitmentDocument original = lock(BATCHES, COLOURS, nonce);
        String publishedHash = commitments.commit(original).hashHex();

        // Someone edits the database: batches 1 and 2 trade colours.
        List<Allocation> tampered = new ArrayList<>(original.allocations());
        long colourOfOne = tampered.get(0).colourId();
        long colourOfTwo = tampered.get(1).colourId();
        tampered.set(0, new Allocation(1, colourOfTwo));
        tampered.set(1, new Allocation(2, colourOfOne));

        CommitmentDocument altered = new CommitmentDocument(original.drawId(), original.eventId(),
                original.lockedAt(), original.algorithm(), original.batchIds(),
                original.colourIds(), tampered, nonce);

        VerificationOutcome outcome = verification.verify(altered, publishedHash);

        assertFalse(outcome.matches(),
                "a swap between two batches must not survive verification");
        assertTrue(outcome.summary().startsWith("FAILED"));
    }

    @Test
    @DisplayName("Re-running the allocation after lock produces a different hash")
    void aSecretReshuffleIsDetected() {
        String nonce = commitments.newNonce();
        CommitmentDocument original = lock(BATCHES, COLOURS, nonce);
        String publishedHash = commitments.commit(original).hashHex();

        // The whole draw is quietly re-run with the same inputs and the same nonce.
        CommitmentDocument reshuffled = lock(BATCHES, COLOURS, nonce);

        // Guard against the 1-in-20! chance the reshuffle reproduces the original.
        if (reshuffled.allocations().equals(original.allocations())) {
            return;
        }
        assertFalse(verification.verify(reshuffled, publishedHash).matches());
    }

    @Test
    @DisplayName("A substituted nonce cannot rescue an altered allocation table")
    void aReplacedNonceDoesNotHelp() {
        CommitmentDocument original = lock(BATCHES, COLOURS, commitments.newNonce());
        String publishedHash = commitments.commit(original).hashHex();

        CommitmentDocument reNonced = new CommitmentDocument(original.drawId(), original.eventId(),
                original.lockedAt(), original.algorithm(), original.batchIds(),
                original.colourIds(), original.allocations(), commitments.newNonce());

        assertFalse(verification.verify(reNonced, publishedHash).matches());
    }

    @Test
    @DisplayName("Backdating or advancing the lock timestamp is detected")
    void aChangedLockTimeIsDetected() {
        String nonce = commitments.newNonce();
        CommitmentDocument original = lock(BATCHES, COLOURS, nonce);
        String publishedHash = commitments.commit(original).hashHex();

        CommitmentDocument backdated = new CommitmentDocument(original.drawId(), original.eventId(),
                original.lockedAt().minusSeconds(600), original.algorithm(), original.batchIds(),
                original.colourIds(), original.allocations(), nonce);

        assertFalse(verification.verify(backdated, publishedHash).matches());
    }

    @Test
    @DisplayName("A draw with a surplus colour verifies, and the unused colour is on the record")
    void aDrawWithAnUnusedColourVerifies() {
        List<Long> nineteenBatches = LongStream.rangeClosed(1, 19).boxed().toList();
        CommitmentDocument document = lock(nineteenBatches, COLOURS, commitments.newNonce());
        String publishedHash = commitments.commit(document).hashHex();

        assertTrue(verification.verify(document, publishedHash).matches());
        assertEquals(1, document.unusedColourIds().size(),
                "the colour nobody received is part of the committed record");
        assertTrue(document.canonicalForm().contains("colours=" + COLOURS.get(0)),
                "all 20 offered colours stay in the canonical form");
    }

    @Test
    void aBlankExpectedHashIsRejected() {
        CommitmentDocument document = lock(BATCHES, COLOURS, commitments.newNonce());
        assertThrows(IllegalArgumentException.class, () -> verification.verify(document, null));
        assertThrows(IllegalArgumentException.class, () -> verification.verify(document, "  "));
        assertThrows(IllegalArgumentException.class,
                () -> verification.verify(null, "0".repeat(64)));
    }

    @Test
    @DisplayName("A wrong-length hash fails rather than throwing")
    void aTruncatedHashSimplyFailsVerification() {
        CommitmentDocument document = lock(BATCHES, COLOURS, commitments.newNonce());
        String publishedHash = commitments.commit(document).hashHex();

        assertFalse(verification.verify(document, publishedHash.substring(0, 32)).matches());
    }
}
