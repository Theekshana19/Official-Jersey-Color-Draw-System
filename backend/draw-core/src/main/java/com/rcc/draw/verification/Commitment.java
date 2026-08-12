package com.rcc.draw.verification;

/**
 * The published commitment to a draw's allocations.
 *
 * @param formatVersion which canonical form produced the hash
 * @param hashHex       SHA-256 of the canonical form, 64 lowercase hex characters
 */
public record Commitment(String formatVersion, String hashHex) {

    public Commitment {
        if (hashHex == null || hashHex.length() != 64 || !hashHex.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("hashHex must be 64 lowercase hex characters.");
        }
    }

    /**
     * Abbreviated uppercase form for a projector at the back of a hall, or a printed record:
     * {@code 8E91C4A7…73BD}.
     *
     * <p>Display only. Verification always uses the full 64 characters.
     */
    public String displayForm() {
        String upper = hashHex.toUpperCase();
        return upper.substring(0, 8) + "…" + upper.substring(upper.length() - 4);
    }
}
