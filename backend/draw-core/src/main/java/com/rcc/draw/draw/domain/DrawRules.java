package com.rcc.draw.draw.domain;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Pure guards for the allocation inputs. No I/O, no framework, no persistence.
 *
 * <p>These are re-checked inside the lock transaction, not only when the admin screen renders,
 * because the gap between "validation looked fine" and "lock pressed" is exactly where a batch
 * gets withdrawn.
 *
 * <p>See docs/00-domain-model.md §6.
 */
public final class DrawRules {

    private DrawRules() {
    }

    /**
     * Validates the two id lists the allocation engine will run against.
     *
     * <p>The capacity rule is {@code batches <= colours}, not {@code batches == colours}
     * (INV-5). Surplus colours are legitimate and simply go unused. Requiring exact equality
     * would let a single afternoon-of withdrawal block the entire ceremony.
     *
     * @throws DrawValidationException with the failing rule id
     */
    public static void validateAllocationInputs(List<Long> batchIds, List<Long> colourIds) {
        requireNoNullElements("V-1", batchIds, "batch id list");
        requireNoNullElements("V-2", colourIds, "colour id list");

        if (batchIds.isEmpty()) {
            throw new DrawValidationException("V-1", "A draw needs at least one eligible batch.");
        }
        requireDistinct("V-1", batchIds, "Batch ids");
        requireDistinct("V-4", colourIds, "Colour ids");

        if (batchIds.size() > colourIds.size()) {
            throw new DrawValidationException("V-2",
                    "Not enough colours: " + batchIds.size() + " eligible batches but only "
                            + colourIds.size() + " active colours.");
        }
    }

    /**
     * How many colours will be left over. A positive value is a normal, lockable state that the
     * confirmation dialog must display rather than treat as an error.
     */
    public static int unusedColourCount(int batchCount, int colourCount) {
        if (batchCount < 0 || colourCount < 0) {
            throw new IllegalArgumentException("Counts cannot be negative.");
        }
        if (batchCount > colourCount) {
            throw new DrawValidationException("V-2",
                    "Not enough colours: " + batchCount + " batches, " + colourCount + " colours.");
        }
        return colourCount - batchCount;
    }

    private static void requireNoNullElements(String ruleId, List<Long> ids, String what) {
        if (ids == null) {
            throw new DrawValidationException(ruleId, "The " + what + " is missing.");
        }
        for (Long id : ids) {
            if (id == null) {
                throw new DrawValidationException(ruleId, "The " + what + " contains a null id.");
            }
        }
    }

    private static void requireDistinct(String ruleId, List<Long> ids, String what) {
        Set<Long> seen = new HashSet<>();
        for (Long id : ids) {
            if (!seen.add(id)) {
                throw new DrawValidationException(ruleId, what + " must be unique; " + id
                        + " appears more than once.");
            }
        }
    }
}
