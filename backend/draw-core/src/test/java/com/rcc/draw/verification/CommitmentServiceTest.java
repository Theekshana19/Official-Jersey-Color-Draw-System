package com.rcc.draw.verification;

import com.rcc.draw.draw.domain.allocation.Allocation;
import com.rcc.draw.draw.domain.allocation.AllocationResult;
import com.rcc.draw.draw.domain.allocation.DrawAllocationEngine;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CommitmentServiceTest {

    /** All-zero nonce. Test fixture only — a real draw uses 32 bytes from SecureRandom. */
    private static final String ZERO_NONCE =
            Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);

    /**
     * Golden hash computed independently of this codebase, with GNU coreutils:
     * <pre>
     * printf 'RCC-COMMITMENT-V1\ndrawId=…\nnonce=AAA…' | sha256sum
     * </pre>
     * 224 bytes, no trailing newline. If this assertion ever fails, the canonical form has
     * drifted and every previously published verification record has become unverifiable.
     */
    private static final String GOLDEN_HASH =
            "e713886c825c02f91c6ec099e9cf0f6bd90c3def79b4853d36f394b7d2ee9e89";

    private final CommitmentService service = new CommitmentService();

    private static CommitmentDocument example(String nonce) {
        return new CommitmentDocument(
                "RCC-2026-001",
                1L,
                Instant.parse("2026-08-10T18:00:03.412Z"),
                "RCC_SECURE_SHUFFLE_V1",
                List.of(1L, 2L, 3L),
                List.of(10L, 20L, 30L, 40L),
                List.of(new Allocation(1, 30), new Allocation(2, 10), new Allocation(3, 40)),
                nonce);
    }

    @Test
    @DisplayName("The canonical form is byte-exact: nine lines, LF separated, no trailing newline")
    void canonicalFormMatchesTheSpecificationExactly() {
        String expected = """
                RCC-COMMITMENT-V1
                drawId=RCC-2026-001
                eventId=1
                lockedAt=2026-08-10T18:00:03.412Z
                algorithm=RCC_SECURE_SHUFFLE_V1
                batches=1,2,3
                colours=10,20,30,40
                allocations=1:30,2:10,3:40
                nonce=""" + ZERO_NONCE;

        String actual = example(ZERO_NONCE).canonicalForm();

        assertEquals(expected, actual);
        assertEquals(224, actual.getBytes(StandardCharsets.UTF_8).length);
        assertEquals(9, actual.split("\n", -1).length, "exactly nine lines");
        assertFalse(actual.endsWith("\n"), "no trailing newline");
        assertFalse(actual.contains("\r"), "LF only, never CRLF");
    }

    @Test
    @DisplayName("The hash matches a value computed by an external SHA-256 implementation")
    void hashMatchesTheIndependentlyComputedGoldenValue() {
        Commitment commitment = service.commit(example(ZERO_NONCE));

        assertEquals(GOLDEN_HASH, commitment.hashHex());
        assertEquals(CommitmentDocument.FORMAT_VERSION, commitment.formatVersion());
        assertEquals("E713886C…9E89", commitment.displayForm());
    }

    @Test
    @DisplayName("Facts supplied in a different order produce the same hash")
    void theCanonicalFormIsOrderIndependent() {
        CommitmentDocument scrambled = new CommitmentDocument(
                "RCC-2026-001",
                1L,
                Instant.parse("2026-08-10T18:00:03.412Z"),
                "RCC_SECURE_SHUFFLE_V1",
                List.of(3L, 1L, 2L),
                List.of(40L, 10L, 30L, 20L),
                List.of(new Allocation(3, 40), new Allocation(1, 30), new Allocation(2, 10)),
                ZERO_NONCE);

        assertEquals(GOLDEN_HASH, service.commit(scrambled).hashHex(),
                "a third party holding the same facts in another order must reproduce the hash");
    }

    @Test
    @DisplayName("Sub-millisecond precision is truncated so the form stays reproducible")
    void timestampsAreTruncatedToMilliseconds() {
        CommitmentDocument precise = new CommitmentDocument(
                "RCC-2026-001", 1L,
                Instant.parse("2026-08-10T18:00:03.412987654Z"),
                "RCC_SECURE_SHUFFLE_V1",
                List.of(1L, 2L, 3L),
                List.of(10L, 20L, 30L, 40L),
                List.of(new Allocation(1, 30), new Allocation(2, 10), new Allocation(3, 40)),
                ZERO_NONCE);

        assertTrue(precise.canonicalForm().contains("lockedAt=2026-08-10T18:00:03.412Z"));
        assertEquals(GOLDEN_HASH, service.commit(precise).hashHex());
    }

    @Test
    @DisplayName("Swapping any two batches' colours changes the hash")
    void tamperingWithAnAllocationBreaksTheHash() {
        CommitmentDocument tampered = new CommitmentDocument(
                "RCC-2026-001", 1L,
                Instant.parse("2026-08-10T18:00:03.412Z"),
                "RCC_SECURE_SHUFFLE_V1",
                List.of(1L, 2L, 3L),
                List.of(10L, 20L, 30L, 40L),
                List.of(new Allocation(1, 10), new Allocation(2, 30), new Allocation(3, 40)),
                ZERO_NONCE);

        assertNotEquals(GOLDEN_HASH, service.commit(tampered).hashHex());
    }

    @Test
    @DisplayName("Substituting an unused colour for an allocated one changes the hash")
    void tamperingWithASingleColourBreaksTheHash() {
        CommitmentDocument tampered = new CommitmentDocument(
                "RCC-2026-001", 1L,
                Instant.parse("2026-08-10T18:00:03.412Z"),
                "RCC_SECURE_SHUFFLE_V1",
                List.of(1L, 2L, 3L),
                List.of(10L, 20L, 30L, 40L),
                List.of(new Allocation(1, 20), new Allocation(2, 10), new Allocation(3, 40)),
                ZERO_NONCE);

        assertNotEquals(GOLDEN_HASH, service.commit(tampered).hashHex());
    }

    @Test
    void everyFieldIsCoveredByTheHash() {
        String baseline = service.commit(example(ZERO_NONCE)).hashHex();
        Instant at = Instant.parse("2026-08-10T18:00:03.412Z");
        List<Allocation> allocations =
                List.of(new Allocation(1, 30), new Allocation(2, 10), new Allocation(3, 40));

        assertNotEquals(baseline, service.commit(new CommitmentDocument("RCC-2026-002", 1L, at,
                "RCC_SECURE_SHUFFLE_V1", List.of(1L, 2L, 3L), List.of(10L, 20L, 30L, 40L),
                allocations, ZERO_NONCE)).hashHex(), "drawId must be covered");

        assertNotEquals(baseline, service.commit(new CommitmentDocument("RCC-2026-001", 2L, at,
                "RCC_SECURE_SHUFFLE_V1", List.of(1L, 2L, 3L), List.of(10L, 20L, 30L, 40L),
                allocations, ZERO_NONCE)).hashHex(), "eventId must be covered");

        assertNotEquals(baseline, service.commit(new CommitmentDocument("RCC-2026-001", 1L,
                at.plusMillis(1), "RCC_SECURE_SHUFFLE_V1", List.of(1L, 2L, 3L),
                List.of(10L, 20L, 30L, 40L), allocations, ZERO_NONCE)).hashHex(),
                "lockedAt must be covered");

        assertNotEquals(baseline, service.commit(new CommitmentDocument("RCC-2026-001", 1L, at,
                "RCC_SECURE_SHUFFLE_V2", List.of(1L, 2L, 3L), List.of(10L, 20L, 30L, 40L),
                allocations, ZERO_NONCE)).hashHex(), "algorithm must be covered");

        // Swap the one *unused* colour (20 → 50) so the allocations stay valid while the
        // offered set changes. The hash must still move.
        assertNotEquals(baseline, service.commit(new CommitmentDocument("RCC-2026-001", 1L, at,
                "RCC_SECURE_SHUFFLE_V1", List.of(1L, 2L, 3L), List.of(10L, 30L, 40L, 50L),
                allocations, ZERO_NONCE)).hashHex(), "the offered colour set must be covered");

        assertNotEquals(baseline, service.commit(example(service.newNonce())).hashHex(),
                "the nonce must be covered");
    }

    @Test
    @DisplayName("Unused colours are reported without being allocated")
    void unusedColoursAreDerivedFromTheDocument() {
        assertEquals(List.of(20L), example(ZERO_NONCE).unusedColourIds());
    }

    // --- nonce -----------------------------------------------------------------

    @Test
    void generatedNoncesAre32BytesOfBase64UrlWithoutPadding() {
        String nonce = service.newNonce();

        assertEquals(43, nonce.length());
        assertFalse(nonce.contains("="), "must not be padded");
        assertFalse(nonce.contains("+") || nonce.contains("/"), "must use the URL-safe alphabet");
        assertEquals(32, Base64.getUrlDecoder().decode(nonce).length);
    }

    @Test
    @DisplayName("Nonces do not repeat across draws")
    void noncesAreUnique() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 10_000; i++) {
            assertTrue(seen.add(service.newNonce()), "nonce collision");
        }
    }

    @Test
    void malformedNoncesAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> example(null));
        assertThrows(IllegalArgumentException.class, () -> example(""));
        assertThrows(IllegalArgumentException.class, () -> example("not-base64!!"),
                "invalid alphabet");
        assertThrows(IllegalArgumentException.class,
                () -> example(Base64.getUrlEncoder().withoutPadding()
                        .encodeToString(new byte[16])),
                "16 bytes is too short to make the commitment hiding");
        assertThrows(IllegalArgumentException.class,
                () -> example(Base64.getUrlEncoder().encodeToString(new byte[30])),
                "padded encodings are rejected");
    }

    @Test
    @DisplayName("The redacted summary never contains the nonce")
    void redactedSummaryHidesTheNonce() {
        String realNonce = service.newNonce();
        String summary = example(realNonce).redactedSummary();

        assertFalse(summary.contains(realNonce), "the nonce must never reach a log");
        assertTrue(summary.contains("<redacted>"));
        assertTrue(summary.contains("RCC-2026-001"));
    }

    // --- document consistency --------------------------------------------------

    @Test
    @DisplayName("A document cannot commit to an allocation table that violates the invariants")
    void inconsistentDocumentsCannotBeBuilt() {
        Instant at = Instant.parse("2026-08-10T18:00:03.412Z");

        assertThrows(IllegalArgumentException.class, () -> new CommitmentDocument(
                "RCC-2026-001", 1L, at, "RCC_SECURE_SHUFFLE_V1",
                List.of(1L, 2L, 3L), List.of(10L, 20L, 30L),
                List.of(new Allocation(1, 10), new Allocation(2, 20)),
                ZERO_NONCE), "INV-3: a batch with no allocation");

        assertThrows(IllegalArgumentException.class, () -> new CommitmentDocument(
                "RCC-2026-001", 1L, at, "RCC_SECURE_SHUFFLE_V1",
                List.of(1L, 2L), List.of(10L, 20L),
                List.of(new Allocation(1, 10), new Allocation(1, 20)),
                ZERO_NONCE), "INV-1: one batch, two colours");

        assertThrows(IllegalArgumentException.class, () -> new CommitmentDocument(
                "RCC-2026-001", 1L, at, "RCC_SECURE_SHUFFLE_V1",
                List.of(1L, 2L), List.of(10L, 20L),
                List.of(new Allocation(1, 10), new Allocation(2, 10)),
                ZERO_NONCE), "INV-2: one colour, two batches");

        assertThrows(IllegalArgumentException.class, () -> new CommitmentDocument(
                "RCC-2026-001", 1L, at, "RCC_SECURE_SHUFFLE_V1",
                List.of(1L, 2L), List.of(10L, 20L),
                List.of(new Allocation(1, 10), new Allocation(99, 20)),
                ZERO_NONCE), "allocation references a non-participant");

        assertThrows(IllegalArgumentException.class, () -> new CommitmentDocument(
                "RCC-2026-001", 1L, at, "RCC_SECURE_SHUFFLE_V1",
                List.of(1L, 2L), List.of(10L, 20L),
                List.of(new Allocation(1, 10), new Allocation(2, 99)),
                ZERO_NONCE), "allocation references a colour that was never offered");
    }

    @Test
    void aDrawIdThatWouldBreakTheFormatIsRejected() {
        Instant at = Instant.parse("2026-08-10T18:00:03.412Z");
        for (String bad : List.of("RCC\n2026", "RCC=2026", "  ")) {
            assertThrows(IllegalArgumentException.class, () -> new CommitmentDocument(
                    bad, 1L, at, "RCC_SECURE_SHUFFLE_V1", List.of(1L), List.of(10L),
                    List.of(new Allocation(1, 10)), ZERO_NONCE));
        }
    }

    @Test
    @DisplayName("A realistic 20-batch draw commits end to end")
    void engineOutputCommitsCleanly() {
        List<Long> batches = LongStream.rangeClosed(1, 20).boxed().toList();
        List<Long> colours = LongStream.rangeClosed(101, 120).boxed().toList();
        AllocationResult result = new DrawAllocationEngine(new Random(42L))
                .allocate(batches, colours);

        CommitmentDocument document = new CommitmentDocument(
                "RCC-2026-001", 1L, Instant.now(), result.algorithmVersion(),
                batches, colours, result.allocations(), service.newNonce());

        Commitment commitment = service.commit(document);

        assertEquals(64, commitment.hashHex().length());
        assertTrue(document.unusedColourIds().isEmpty());
        assertEquals(20, document.allocations().size());

        List<Long> batchOrder = new ArrayList<>();
        document.allocations().forEach(a -> batchOrder.add(a.batchId()));
        assertEquals(batchOrder.stream().sorted().toList(), batchOrder,
                "the document sorts allocations by batch id regardless of engine output order");
    }
}
