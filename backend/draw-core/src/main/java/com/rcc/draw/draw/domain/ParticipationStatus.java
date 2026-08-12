package com.rcc.draw.draw.domain;

/**
 * Administrative decision, made before the lock, about whether a batch is part of the draw.
 *
 * <p>Only {@link #ELIGIBLE} batches enter the allocation. This is <em>not</em> attendance:
 * see {@link AttendanceStatus}. A batch that is eligible but physically absent is still
 * allocated a colour (INV-4).
 */
public enum ParticipationStatus {

    ELIGIBLE,
    WITHDRAWN,
    DISQUALIFIED;

    public boolean entersAllocation() {
        return this == ELIGIBLE;
    }
}
