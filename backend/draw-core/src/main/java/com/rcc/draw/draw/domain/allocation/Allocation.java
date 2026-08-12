package com.rcc.draw.draw.domain.allocation;

/**
 * One batch's official jersey colour. Immutable by construction and immutable in the database
 * once written (INV-6).
 */
public record Allocation(long batchId, long colourId) {

    @Override
    public String toString() {
        return batchId + ":" + colourId;
    }
}
