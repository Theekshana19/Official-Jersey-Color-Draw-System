package com.rcc.draw.verification;

import com.rcc.draw.draw.domain.allocation.Allocation;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The exact set of facts a draw commits to at lock time, and the byte-exact serialisation that
 * gets hashed. Format {@value #FORMAT_VERSION}, specified in docs/01-verification.md §2.
 *
 * <p>The serialisation is pinned to the character because a commitment scheme whose format is
 * described loosely is a commitment scheme that gets argued about after the ceremony. A
 * verifier who holds the same facts in a different row order must produce the same bytes.
 *
 * <p>Construction validates that the document is internally consistent — the allocations really
 * do cover exactly the declared batches using only declared colours, one each. It is therefore
 * impossible to commit to an allocation table that already violates INV-1, INV-2 or INV-3.
 *
 * @param drawId      public draw id, e.g. {@code RCC-2026-001}
 * @param eventId     owning event
 * @param lockedAt    truncated to milliseconds on construction so the canonical form is stable
 * @param algorithm   {@code DrawAllocationEngine.ALGORITHM_VERSION} at the time of the draw
 * @param batchIds    every participating batch
 * @param colourIds   every colour offered, including those that went unused
 * @param allocations one per batch
 * @param nonce       32 random bytes, base64url without padding; <strong>secret</strong> until
 *                    the verification package is published at completion
 */
public record CommitmentDocument(
        String drawId,
        long eventId,
        Instant lockedAt,
        String algorithm,
        List<Long> batchIds,
        List<Long> colourIds,
        List<Allocation> allocations,
        String nonce) {

    /** Magic string on line 1 of the canonical form. */
    public static final String FORMAT_VERSION = "RCC-COMMITMENT-V1";

    /** Nonce length in bytes. 32 bytes defeats brute-force preimage search over 20! ≈ 2^61. */
    public static final int NONCE_BYTES = 32;

    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter
            .ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'")
            .withZone(ZoneOffset.UTC);

    public CommitmentDocument {
        if (drawId == null || drawId.isBlank()) {
            throw new IllegalArgumentException("drawId is required.");
        }
        if (drawId.indexOf('\n') >= 0 || drawId.indexOf('=') >= 0) {
            throw new IllegalArgumentException(
                    "drawId must not contain a newline or '=': it would break the canonical form.");
        }
        if (algorithm == null || algorithm.isBlank()) {
            throw new IllegalArgumentException("algorithm is required.");
        }
        if (lockedAt == null) {
            throw new IllegalArgumentException("lockedAt is required.");
        }
        requireValidNonce(nonce);

        batchIds = sortedDistinct(batchIds, "batchIds");
        colourIds = sortedDistinct(colourIds, "colourIds");
        if (batchIds.isEmpty()) {
            throw new IllegalArgumentException("batchIds must not be empty.");
        }
        if (colourIds.isEmpty()) {
            throw new IllegalArgumentException("colourIds must not be empty.");
        }

        allocations = List.copyOf(allocations).stream()
                .sorted(Comparator.comparingLong(Allocation::batchId))
                .toList();
        validateAllocations(allocations, batchIds, colourIds);

        lockedAt = lockedAt.truncatedTo(ChronoUnit.MILLIS);
    }

    /**
     * The nine-line document that gets hashed. Lines joined with a single {@code \n} and
     * <strong>no trailing newline</strong>.
     */
    public String canonicalForm() {
        return FORMAT_VERSION + "\n"
                + "drawId=" + drawId + "\n"
                + "eventId=" + eventId + "\n"
                + "lockedAt=" + TIMESTAMP.format(lockedAt) + "\n"
                + "algorithm=" + algorithm + "\n"
                + "batches=" + joinIds(batchIds) + "\n"
                + "colours=" + joinIds(colourIds) + "\n"
                + "allocations=" + joinAllocations(allocations) + "\n"
                + "nonce=" + nonce;
    }

    /** Colours offered but not allocated to any batch (INV-5). */
    public List<Long> unusedColourIds() {
        Set<Long> used = allocations.stream()
                .map(Allocation::colourId)
                .collect(Collectors.toSet());
        return colourIds.stream().filter(id -> !used.contains(id)).toList();
    }

    /**
     * Copy of this document with the nonce stripped, for any context that must not leak it —
     * logs, pre-completion API responses, error reports.
     */
    public String redactedSummary() {
        return FORMAT_VERSION + " drawId=" + drawId + " eventId=" + eventId
                + " lockedAt=" + TIMESTAMP.format(lockedAt) + " algorithm=" + algorithm
                + " batches=" + batchIds.size() + " colours=" + colourIds.size()
                + " allocations=" + allocations.size() + " nonce=<redacted>";
    }

    private static String joinIds(List<Long> ids) {
        return ids.stream().map(String::valueOf).collect(Collectors.joining(","));
    }

    private static String joinAllocations(List<Allocation> allocations) {
        return allocations.stream()
                .map(a -> a.batchId() + ":" + a.colourId())
                .collect(Collectors.joining(","));
    }

    private static List<Long> sortedDistinct(List<Long> ids, String field) {
        if (ids == null) {
            throw new IllegalArgumentException(field + " is required.");
        }
        Set<Long> seen = new HashSet<>();
        for (Long id : ids) {
            if (id == null) {
                throw new IllegalArgumentException(field + " must not contain nulls.");
            }
            if (!seen.add(id)) {
                throw new IllegalArgumentException(field + " must be unique; " + id + " repeats.");
            }
        }
        return ids.stream().sorted().toList();
    }

    private static void validateAllocations(List<Allocation> allocations,
                                            List<Long> batchIds,
                                            List<Long> colourIds) {
        if (allocations.size() != batchIds.size()) {
            throw new IllegalArgumentException("INV-3: " + batchIds.size() + " batches but "
                    + allocations.size() + " allocations.");
        }
        Set<Long> batchSet = new HashSet<>(batchIds);
        Set<Long> colourSet = new HashSet<>(colourIds);
        Set<Long> seenBatches = new HashSet<>();
        Set<Long> seenColours = new HashSet<>();

        for (Allocation a : allocations) {
            if (!batchSet.contains(a.batchId())) {
                throw new IllegalArgumentException(
                        "Allocation references batch " + a.batchId() + ", which is not a participant.");
            }
            if (!colourSet.contains(a.colourId())) {
                throw new IllegalArgumentException(
                        "Allocation references colour " + a.colourId() + ", which was not offered.");
            }
            if (!seenBatches.add(a.batchId())) {
                throw new IllegalArgumentException(
                        "INV-1: batch " + a.batchId() + " has more than one colour.");
            }
            if (!seenColours.add(a.colourId())) {
                throw new IllegalArgumentException(
                        "INV-2: colour " + a.colourId() + " is allocated to more than one batch.");
            }
        }
    }

    private static void requireValidNonce(String nonce) {
        if (nonce == null || nonce.isBlank()) {
            throw new IllegalArgumentException("nonce is required.");
        }
        byte[] decoded;
        try {
            decoded = Base64.getUrlDecoder().decode(nonce);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(
                    "nonce must be base64url (RFC 4648 §5) without padding.", e);
        }
        if (decoded.length != NONCE_BYTES) {
            throw new IllegalArgumentException(
                    "nonce must decode to exactly " + NONCE_BYTES + " bytes, got " + decoded.length + ".");
        }
        if (nonce.indexOf('=') >= 0) {
            throw new IllegalArgumentException("nonce must not be padded.");
        }
    }
}
