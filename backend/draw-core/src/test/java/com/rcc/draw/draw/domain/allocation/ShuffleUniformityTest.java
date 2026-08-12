package com.rcc.draw.draw.domain.allocation;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The fairness claim the whole tournament rests on: no batch has a better chance of any colour
 * than any other, so the order teams spin in is irrelevant.
 *
 * <p>Every test seeds the generator deterministically, so the chi-square statistics below are
 * fixed values rather than samples — these tests cannot flake. The real {@code SecureRandom}
 * path is exercised for structural validity in {@link DrawAllocationEngineTest}; statistical
 * quality of the platform CSPRNG is not this suite's job.
 */
class ShuffleUniformityTest {

    /** Chi-square critical value, p = 0.001, df = 23 (24 permutations of 4 items). */
    private static final double CHI2_CRITICAL_DF23 = 49.728;

    /** Chi-square critical value, p = 0.001, df = 19 (20 colours). */
    private static final double CHI2_CRITICAL_DF19 = 43.820;

    private static List<Long> ids(long from, long toInclusive) {
        return LongStream.rangeClosed(from, toInclusive).boxed().toList();
    }

    private static double chiSquare(Iterable<Integer> observed, double expectedPerCell) {
        double sum = 0;
        for (int count : observed) {
            double delta = count - expectedPerCell;
            sum += (delta * delta) / expectedPerCell;
        }
        return sum;
    }

    @Test
    @DisplayName("All 24 permutations of a 4-colour draw occur at statistically equal rates")
    void allPermutationsAreEquallyLikely() {
        int trials = 240_000;
        DrawAllocationEngine engine = new DrawAllocationEngine(new Random(20260810L));
        List<Long> batches = ids(1, 4);
        List<Long> colours = ids(10, 13);

        Map<String, Integer> counts = new HashMap<>();
        for (int i = 0; i < trials; i++) {
            counts.merge(signature(engine.allocate(batches, colours)), 1, Integer::sum);
        }

        assertEquals(24, counts.size(), "every one of the 24 permutations must be reachable");
        double chi = chiSquare(counts.values(), trials / 24.0);
        assertTrue(chi < CHI2_CRITICAL_DF23,
                "shuffle is not uniform over permutations: chi-square " + chi
                        + " exceeds " + CHI2_CRITICAL_DF23);
    }

    @Test
    @DisplayName("The uniformity test above actually detects a biased shuffle")
    void theUniformityTestHasPower() {
        int trials = 240_000;
        Random random = new Random(20260810L);
        Map<String, Integer> counts = new HashMap<>();

        for (int i = 0; i < trials; i++) {
            counts.merge(signature(naivelyBiasedShuffle(ids(10, 13), random)), 1, Integer::sum);
        }

        double chi = chiSquare(counts.values(), trials / 24.0);
        assertTrue(chi > CHI2_CRITICAL_DF23,
                "the classic nextInt(size) shuffle bug should be caught by this threshold, "
                        + "but produced chi-square " + chi);
    }

    @Test
    @DisplayName("Across 100k draws, every batch receives every colour about 1/20 of the time")
    void noBatchIsFavouredForAnyColour() {
        int trials = 100_000;
        int n = 20;
        DrawAllocationEngine engine = new DrawAllocationEngine(new Random(987654321L));
        List<Long> batches = ids(1, n);
        List<Long> colours = ids(101, 100 + n);

        // counts[batchIndex][colourIndex]
        int[][] counts = new int[n][n];
        for (int i = 0; i < trials; i++) {
            for (Allocation a : engine.allocate(batches, colours).allocations()) {
                counts[(int) (a.batchId() - 1)][(int) (a.colourId() - 101)]++;
            }
        }

        double expected = trials / (double) n;
        for (int b = 0; b < n; b++) {
            List<Integer> row = new ArrayList<>(n);
            for (int c = 0; c < n; c++) {
                row.add(counts[b][c]);
            }
            double chi = chiSquare(row, expected);
            assertTrue(chi < CHI2_CRITICAL_DF19,
                    "batch " + (b + 1) + " has a biased colour distribution: chi-square " + chi);
        }
    }

    @Test
    @DisplayName("Spin order is irrelevant: the first and last batch have the same odds")
    void firstAndLastBatchHaveTheSameDistribution() {
        int trials = 100_000;
        int n = 20;
        DrawAllocationEngine engine = new DrawAllocationEngine(new Random(24680L));
        List<Long> batches = ids(1, n);
        List<Long> colours = ids(101, 100 + n);

        int[] firstBatch = new int[n];
        int[] lastBatch = new int[n];
        for (int i = 0; i < trials; i++) {
            AllocationResult result = engine.allocate(batches, colours);
            firstBatch[(int) (result.colourFor(1L) - 101)]++;
            lastBatch[(int) (result.colourFor(n) - 101)]++;
        }

        double expected = trials / (double) n;
        assertTrue(chiSquare(boxed(firstBatch), expected) < CHI2_CRITICAL_DF19,
                "the first batch in the list is not uniformly distributed");
        assertTrue(chiSquare(boxed(lastBatch), expected) < CHI2_CRITICAL_DF19,
                "the last batch in the list is not uniformly distributed");
    }

    @Test
    @DisplayName("When colours outnumber batches, every colour is equally likely to be the unused one")
    void surplusColourSelectionIsAlsoUnbiased() {
        int trials = 100_000;
        int n = 20;
        DrawAllocationEngine engine = new DrawAllocationEngine(new Random(1357L));
        List<Long> batches = ids(1, n - 1);
        List<Long> colours = ids(101, 100 + n);

        int[] unusedCounts = new int[n];
        for (int i = 0; i < trials; i++) {
            AllocationResult result = engine.allocate(batches, colours);
            assertEquals(1, result.unusedColourIds().size());
            unusedCounts[(int) (result.unusedColourIds().getFirst() - 101)]++;
        }

        assertTrue(chiSquare(boxed(unusedCounts), trials / (double) n) < CHI2_CRITICAL_DF19,
                "some colours are more likely than others to be left out");
    }

    private static List<Integer> boxed(int[] values) {
        List<Integer> list = new ArrayList<>(values.length);
        for (int v : values) {
            list.add(v);
        }
        return list;
    }

    private static String signature(AllocationResult result) {
        return result.allocations().stream()
                .map(a -> String.valueOf(a.colourId()))
                .collect(Collectors.joining("-"));
    }

    /**
     * The bug this suite exists to prevent: bound {@code size()} instead of {@code i + 1}. Kept
     * here as a counterexample so the uniformity threshold is demonstrably not vacuous.
     */
    private static AllocationResult naivelyBiasedShuffle(List<Long> colourIds, Random random) {
        List<Long> colours = new ArrayList<>(colourIds);
        for (int i = colours.size() - 1; i > 0; i--) {
            int j = random.nextInt(colours.size());
            Long swap = colours.get(i);
            colours.set(i, colours.get(j));
            colours.set(j, swap);
        }
        List<Allocation> allocations = new ArrayList<>(colours.size());
        for (int i = 0; i < colours.size(); i++) {
            allocations.add(new Allocation(i + 1, colours.get(i)));
        }
        return new AllocationResult("NAIVE_FOR_TEST", allocations, List.of());
    }
}
