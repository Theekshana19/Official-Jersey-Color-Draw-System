package com.rcc.draw.draw.domain.allocation;

import com.rcc.draw.draw.domain.DrawRules;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.random.RandomGenerator;

/**
 * The official randomisation. This class is the reason the rest of the architecture exists.
 *
 * <p>It is deliberately pure: no Spring, no JPA, no clock, no logging, no I/O. Everything it
 * needs arrives as arguments and everything it decides leaves as a return value, so its
 * behaviour can be tested exhaustively and statistically rather than argued about.
 *
 * <h2>Contract</h2>
 * <ul>
 *   <li>Called <strong>exactly once per draw</strong>, inside the lock transaction.</li>
 *   <li>Produces a one-to-one mapping from batches to colours (INV-1, INV-2, INV-3).</li>
 *   <li>Every eligible batch is allocated regardless of attendance (INV-4) — attendance is not
 *       an input to this class at all, which is the strongest possible way to guarantee it.</li>
 *   <li>Surplus colours are permitted and returned as {@code unusedColourIds} (INV-5).</li>
 *   <li>Uniform over all valid mappings: every batch is equally likely to receive every
 *       colour, so spin order confers no advantage.</li>
 * </ul>
 *
 * <h2>Algorithm — {@value #ALGORITHM_VERSION}</h2>
 * <ol>
 *   <li>Validate inputs via {@link DrawRules}.</li>
 *   <li>Sort both id lists ascending, so the result depends only on the <em>set</em> of inputs
 *       and the random stream — never on the order the caller happened to load rows in.</li>
 *   <li>Fisher–Yates shuffle the colour ids using {@code nextInt(i + 1)}.</li>
 *   <li>Assign the first {@code batchCount} shuffled colours to the ascending batch list.</li>
 *   <li>Self-check the bijection before returning.</li>
 * </ol>
 *
 * <p>Step 3 is written out rather than delegated to {@code Collections.shuffle} so that the
 * behaviour recorded as {@value #ALGORITHM_VERSION} is pinned to this source, not to a JDK
 * implementation detail that could change between versions.
 *
 * <p>A uniformly random permutation of the colours, assigned to a fixed batch order, yields a
 * uniformly random injection from batches to colours. Shuffling the batches as well would add
 * no randomness.
 */
public final class DrawAllocationEngine {

    /**
     * Recorded permanently in every draw's verification record. Bump this — never edit the
     * algorithm in place — if the procedure above ever changes, so that historical draws stay
     * attributable to the exact procedure that produced them.
     */
    public static final String ALGORITHM_VERSION = "RCC_SECURE_SHUFFLE_V1";

    private final RandomGenerator random;

    /**
     * Production constructor. Uses {@link SecureRandom}'s default construction, which is seeded
     * from the OS entropy source.
     *
     * <p>Deliberately not {@code SecureRandom.getInstanceStrong()}: on Windows hosts that can
     * block, and blocking inside the lock transaction while an audience watches is a worse
     * outcome than the default CSPRNG, which is entirely adequate here.
     */
    public DrawAllocationEngine() {
        this(new SecureRandom());
    }

    /**
     * Test/verification constructor. Passing a seeded generator makes a draw reproducible, which
     * is useful for distribution tests and useless to an attacker who cannot choose the seed.
     *
     * <p>Never wire a seeded generator into the running application.
     */
    public DrawAllocationEngine(RandomGenerator random) {
        if (random == null) {
            throw new IllegalArgumentException("A random generator is required.");
        }
        this.random = random;
    }

    /**
     * Performs the one and only official allocation for a draw.
     *
     * @param eligibleBatchIds ids of every batch with {@code ParticipationStatus.ELIGIBLE} at
     *                         lock time — attendance is irrelevant and not passed in
     * @param activeColourIds  ids of every active colour offered to this draw
     * @return the complete allocation, ascending by batch id
     * @throws com.rcc.draw.draw.domain.DrawValidationException if the inputs cannot produce a
     *                                                          valid draw
     */
    public AllocationResult allocate(List<Long> eligibleBatchIds, List<Long> activeColourIds) {
        DrawRules.validateAllocationInputs(eligibleBatchIds, activeColourIds);

        List<Long> batches = eligibleBatchIds.stream().sorted().toList();
        List<Long> colours = new ArrayList<>(activeColourIds.stream().sorted().toList());

        shuffleInPlace(colours);

        List<Allocation> allocations = new ArrayList<>(batches.size());
        for (int i = 0; i < batches.size(); i++) {
            allocations.add(new Allocation(batches.get(i), colours.get(i)));
        }

        List<Long> unused = colours.subList(batches.size(), colours.size())
                .stream().sorted().toList();

        AllocationResult result = new AllocationResult(ALGORITHM_VERSION, allocations, unused);
        result.assertBijection(batches);
        return result;
    }

    /**
     * Fisher–Yates, modern (inside-out downward) form.
     *
     * <p>The bound is {@code i + 1}, not {@code size}. Using {@code nextInt(size)} here is the
     * classic shuffle bug: it still looks random, still passes a casual eyeball check, and
     * produces a measurably biased distribution over permutations. {@code ShuffleUniformityTest}
     * enumerates all 24 permutations of a 4-element list specifically to catch that regression.
     */
    private void shuffleInPlace(List<Long> values) {
        for (int i = values.size() - 1; i > 0; i--) {
            int j = random.nextInt(i + 1);
            Long swap = values.get(i);
            values.set(i, values.get(j));
            values.set(j, swap);
        }
    }
}
