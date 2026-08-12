package com.rcc.draw.verification;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Recomputes a draw's commitment from its published facts and compares it to the hash that was
 * shown to the audience at lock time. Backs the admin <em>Verify Draw</em> button, and mirrors
 * exactly what an independent third party does by hand.
 */
public final class VerificationService {

    /**
     * @param matches       whether the recomputed hash equals the one published at lock time
     * @param expectedHash  the hash recorded at lock, as shown on the projector
     * @param computedHash  the hash recomputed from the published facts
     * @param canonicalForm the exact bytes that were hashed, so a verifier can inspect them
     */
    public record VerificationOutcome(
            boolean matches,
            String expectedHash,
            String computedHash,
            String canonicalForm) {

        public String summary() {
            return matches
                    ? "VERIFIED — allocations are unchanged since the draw was locked."
                    : "FAILED — the published allocations do not match the committed hash.";
        }
    }

    /**
     * @param document     the verification package's facts, including the released nonce
     * @param expectedHash the 64-char lowercase hex hash stored at lock time
     */
    public VerificationOutcome verify(CommitmentDocument document, String expectedHash) {
        if (document == null) {
            throw new IllegalArgumentException("A commitment document is required.");
        }
        if (expectedHash == null || expectedHash.isBlank()) {
            throw new IllegalArgumentException("An expected hash is required.");
        }
        String canonicalForm = document.canonicalForm();
        String computed = CommitmentService.sha256Hex(canonicalForm);
        boolean matches = constantTimeEquals(computed, expectedHash);
        return new VerificationOutcome(matches, expectedHash, computed, canonicalForm);
    }

    /**
     * Constant-time comparison. A timing side channel here would be a small leak rather than a
     * catastrophic one, but comparing published hashes is exactly the habit worth keeping.
     */
    private static boolean constantTimeEquals(String a, String b) {
        return MessageDigest.isEqual(
                a.getBytes(StandardCharsets.US_ASCII),
                b.getBytes(StandardCharsets.US_ASCII));
    }
}
