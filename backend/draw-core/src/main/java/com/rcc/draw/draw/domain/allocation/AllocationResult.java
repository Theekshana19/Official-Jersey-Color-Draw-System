package com.rcc.draw.draw.domain.allocation;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The complete output of one official randomisation.
 *
 * @param algorithmVersion  which engine version produced this, recorded permanently in the
 *                          verification record so a draw can always be attributed to an
 *                          algorithm
 * @param allocations       one entry per batch, ascending by {@code batchId}
 * @param unusedColourIds   colours offered to the draw that no batch received, ascending
 */
public record AllocationResult(
        String algorithmVersion,
        List<Allocation> allocations,
        List<Long> unusedColourIds) {

    public AllocationResult {
        allocations = List.copyOf(allocations);
        unusedColourIds = List.copyOf(unusedColourIds);
    }

    public int allocatedCount() {
        return allocations.size();
    }

    public Map<Long, Long> asColourByBatch() {
        return allocations.stream()
                .collect(Collectors.toMap(Allocation::batchId, Allocation::colourId));
    }

    public Map<Long, Long> asBatchByColour() {
        return allocations.stream()
                .collect(Collectors.toMap(Allocation::colourId, Allocation::batchId));
    }

    public long colourFor(long batchId) {
        return allocations.stream()
                .filter(a -> a.batchId() == batchId)
                .map(Allocation::colourId)
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("No allocation for batch " + batchId));
    }

    /**
     * Self-check that the result is a genuine one-to-one mapping (INV-1, INV-2, INV-3).
     * Called by the engine before returning; the same properties are independently enforced by
     * unique indexes in MSSQL, so a bug here cannot silently corrupt a draw.
     */
    void assertBijection(List<Long> expectedBatchIds) {
        if (allocations.size() != expectedBatchIds.size()) {
            throw new IllegalStateException("INV-3 violated: " + expectedBatchIds.size()
                    + " batches but " + allocations.size() + " allocations.");
        }
        long distinctBatches = allocations.stream().map(Allocation::batchId).distinct().count();
        if (distinctBatches != allocations.size()) {
            throw new IllegalStateException("INV-1 violated: a batch received more than one colour.");
        }
        long distinctColours = allocations.stream().map(Allocation::colourId).distinct().count();
        if (distinctColours != allocations.size()) {
            throw new IllegalStateException("INV-2 violated: a colour was assigned to more than one batch.");
        }
        Set<Long> allocated = allocations.stream()
                .map(Allocation::batchId)
                .collect(Collectors.toSet());
        for (Long batchId : expectedBatchIds) {
            if (!allocated.contains(batchId)) {
                throw new IllegalStateException("INV-3 violated: batch " + batchId + " has no allocation.");
            }
        }
    }
}
