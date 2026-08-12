package com.rcc.draw.draw.domain.allocation;

import com.rcc.draw.draw.domain.DrawValidationException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Structural correctness of the official allocation. Distribution is covered separately. */
class DrawAllocationEngineTest {

    private static List<Long> ids(long from, long toInclusive) {
        return LongStream.rangeClosed(from, toInclusive).boxed().toList();
    }

    private static DrawAllocationEngine seeded(long seed) {
        return new DrawAllocationEngine(new Random(seed));
    }

    @Test
    @DisplayName("A 20-batch, 20-colour draw allocates every batch exactly one distinct colour")
    void twentyByTwentyIsAPerfectBijection() {
        AllocationResult result = seeded(1L).allocate(ids(1, 20), ids(101, 120));

        assertEquals(20, result.allocatedCount());
        assertEquals(20, result.allocations().stream().map(Allocation::batchId).distinct().count(),
                "INV-1: each batch appears once");
        assertEquals(20, result.allocations().stream().map(Allocation::colourId).distinct().count(),
                "INV-2: each colour appears once");
        assertEquals(Set.copyOf(ids(1, 20)),
                result.allocations().stream().map(Allocation::batchId).collect(Collectors.toSet()),
                "INV-3: every batch is allocated");
        assertTrue(result.unusedColourIds().isEmpty());
    }

    @Test
    @DisplayName("19 batches against 20 colours locks fine and reports the one unused colour")
    void surplusColoursAreAllowedAndReported() {
        AllocationResult result = seeded(2L).allocate(ids(1, 19), ids(101, 120));

        assertEquals(19, result.allocatedCount());
        assertEquals(1, result.unusedColourIds().size(), "INV-5: one colour goes unused");

        Set<Long> allocated = result.allocations().stream()
                .map(Allocation::colourId).collect(Collectors.toSet());
        assertTrue(Collections.disjoint(allocated, result.unusedColourIds()),
                "an unused colour must not also be allocated");
        assertEquals(20, allocated.size() + result.unusedColourIds().size());
    }

    @Test
    @DisplayName("An afternoon-of withdrawal leaving 18 of 20 still produces a valid draw")
    void twoWithdrawalsDoNotBlockTheDraw() {
        AllocationResult result = seeded(3L).allocate(ids(1, 18), ids(101, 120));
        assertEquals(18, result.allocatedCount());
        assertEquals(2, result.unusedColourIds().size());
    }

    @Test
    @DisplayName("Fewer colours than batches is a hard V-2 failure")
    void tooFewColoursIsRejected() {
        DrawValidationException e = assertThrows(DrawValidationException.class,
                () -> seeded(4L).allocate(ids(1, 21), ids(101, 120)));
        assertEquals("V-2", e.ruleId());
    }

    @Test
    void duplicateBatchIdsAreRejected() {
        DrawValidationException e = assertThrows(DrawValidationException.class,
                () -> seeded(5L).allocate(List.of(1L, 2L, 2L), ids(101, 120)));
        assertEquals("V-1", e.ruleId());
    }

    @Test
    void duplicateColourIdsAreRejected() {
        DrawValidationException e = assertThrows(DrawValidationException.class,
                () -> seeded(6L).allocate(List.of(1L, 2L), List.of(101L, 101L)));
        assertEquals("V-4", e.ruleId());
    }

    @Test
    void anEmptyBatchListIsRejected() {
        DrawValidationException e = assertThrows(DrawValidationException.class,
                () -> seeded(7L).allocate(List.of(), ids(101, 120)));
        assertEquals("V-1", e.ruleId());
    }

    @Test
    void nullIdsAreRejected() {
        List<Long> withNull = new ArrayList<>(ids(1, 5));
        withNull.set(2, null);
        assertThrows(DrawValidationException.class,
                () -> seeded(8L).allocate(withNull, ids(101, 120)));
    }

    @Test
    @DisplayName("The result depends on the input set, not the order rows were loaded in")
    void inputOrderDoesNotAffectTheResult() {
        List<Long> batches = new ArrayList<>(ids(1, 20));
        List<Long> colours = new ArrayList<>(ids(101, 120));

        AllocationResult inOrder = seeded(99L).allocate(batches, colours);

        Collections.shuffle(batches, new Random(555L));
        Collections.shuffle(colours, new Random(777L));
        AllocationResult scrambled = seeded(99L).allocate(batches, colours);

        assertEquals(inOrder.allocations(), scrambled.allocations(),
                "the engine canonicalises its inputs, so row order cannot influence a draw");
    }

    @Test
    void allocationsComeBackAscendingByBatchId() {
        AllocationResult result = seeded(10L).allocate(ids(1, 20), ids(101, 120));
        List<Long> batchIds = result.allocations().stream().map(Allocation::batchId).toList();
        assertEquals(batchIds.stream().sorted().toList(), batchIds);
    }

    @Test
    void unusedColoursComeBackAscending() {
        AllocationResult result = seeded(11L).allocate(ids(1, 15), ids(101, 120));
        assertEquals(result.unusedColourIds().stream().sorted().toList(), result.unusedColourIds());
    }

    @Test
    void theAlgorithmVersionIsRecordedOnEveryResult() {
        assertEquals("RCC_SECURE_SHUFFLE_V1",
                seeded(12L).allocate(ids(1, 20), ids(101, 120)).algorithmVersion());
        assertEquals("RCC_SECURE_SHUFFLE_V1", DrawAllocationEngine.ALGORITHM_VERSION);
    }

    @Test
    @DisplayName("2000 draws with the real SecureRandom are all valid bijections")
    void productionRandomAlwaysProducesValidDraws() {
        DrawAllocationEngine engine = new DrawAllocationEngine(new SecureRandom());
        List<Long> batches = ids(1, 20);
        List<Long> colours = ids(101, 120);

        for (int i = 0; i < 2_000; i++) {
            AllocationResult result = engine.allocate(batches, colours);
            assertEquals(20, result.allocatedCount());
            assertEquals(20, result.allocations().stream().map(Allocation::colourId).distinct().count());
            assertEquals(Set.copyOf(batches),
                    result.allocations().stream().map(Allocation::batchId).collect(Collectors.toSet()));
        }
    }

    @Test
    @DisplayName("A single batch against 20 colours is valid — the smallest real draw")
    void oneBatchIsValid() {
        AllocationResult result = seeded(13L).allocate(List.of(2016L), ids(101, 120));
        assertEquals(1, result.allocatedCount());
        assertEquals(19, result.unusedColourIds().size());
        assertEquals(2016L, result.allocations().getFirst().batchId());
    }

    @Test
    void colourForReturnsTheAllocatedColour() {
        AllocationResult result = seeded(14L).allocate(ids(1, 20), ids(101, 120));
        long colour = result.colourFor(7L);
        assertTrue(colour >= 101 && colour <= 120);
        assertEquals(colour, result.asColourByBatch().get(7L));
        assertEquals(7L, result.asBatchByColour().get(colour));
    }
}
