package com.rcc.draw.verification;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * Produces the commitment that is published on the projector the moment a draw locks.
 *
 * <p>Pure apart from nonce generation. Wired as a Spring bean in Phase 3 without changing this
 * class.
 */
public final class CommitmentService {

    private final SecureRandom secureRandom;

    public CommitmentService() {
        this(new SecureRandom());
    }

    public CommitmentService(SecureRandom secureRandom) {
        if (secureRandom == null) {
            throw new IllegalArgumentException("A SecureRandom is required.");
        }
        this.secureRandom = secureRandom;
    }

    /**
     * A fresh 32-byte nonce, base64url without padding (43 characters).
     *
     * <p>Must be generated once per draw, stored alongside the hash, never logged, and never
     * returned by any API before the draw reaches {@code COMPLETED}. Its whole purpose is to
     * stop an observer brute-forcing the hidden allocations out of the published hash: the
     * permutation space for twenty batches is only about 2^61, which is searchable. See
     * docs/01-verification.md §4.
     */
    public String newNonce() {
        byte[] bytes = new byte[CommitmentDocument.NONCE_BYTES];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** Hashes the document's canonical form. */
    public Commitment commit(CommitmentDocument document) {
        if (document == null) {
            throw new IllegalArgumentException("A commitment document is required.");
        }
        return new Commitment(CommitmentDocument.FORMAT_VERSION, sha256Hex(document.canonicalForm()));
    }

    /** SHA-256 over the UTF-8 bytes, rendered as 64 lowercase hex characters. */
    static String sha256Hex(String canonicalForm) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(canonicalForm.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 is mandatory in every conformant JRE; this cannot happen.
            throw new IllegalStateException("SHA-256 unavailable.", e);
        }
    }
}
