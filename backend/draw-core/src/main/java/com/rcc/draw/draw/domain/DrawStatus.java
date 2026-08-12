package com.rcc.draw.draw.domain;

/**
 * Lifecycle of a single official draw. See docs/00-domain-model.md §4.
 *
 * <p>{@code LOCKED} means the allocations exist and the commitment hash has been published.
 * {@code LIVE} means reveals are accepted. The gap between them is deliberate: it gives the
 * projector a window to show the commitment hash to the audience before any colour is known.
 */
public enum DrawStatus {

    /** Being configured. Batches and colours may still change. */
    DRAFT,

    /** All pre-lock validation rules pass. Nothing has been allocated yet. */
    READY_FOR_DRAW,

    /** Allocations generated and immutable; commitment published; reveals not yet open. */
    LOCKED,

    /** Ceremony open. Reveals accepted. */
    LIVE,

    /** Every allocation revealed. Terminal. */
    COMPLETED,

    /** Abandoned with a recorded reason. Terminal. Never reused or overwritten. */
    CANCELLED;

    public boolean isTerminal() {
        return this == COMPLETED || this == CANCELLED;
    }

    /** True once allocations exist, i.e. from the lock onwards. */
    public boolean hasAllocations() {
        return this == LOCKED || this == LIVE || this == COMPLETED;
    }
}
