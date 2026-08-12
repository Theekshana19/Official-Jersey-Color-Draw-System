package com.rcc.draw.draw.domain;

/**
 * The complete set of actions that can move a draw between states.
 *
 * <p>Note what is absent: there is no {@code RESHUFFLE}, {@code REGENERATE}, {@code SWAP},
 * {@code REASSIGN}, {@code RESET}, or {@code UNLOCK}. Those operations are not hidden behind a
 * permission or greyed out in the UI — they do not exist anywhere in the system, so no
 * combination of API calls can produce them. That absence is the enforcement mechanism for
 * INV-6.
 */
public enum DrawAction {

    /** Validation passed: DRAFT → READY_FOR_DRAW. */
    MARK_READY_FOR_DRAW,

    /** Validation broke, e.g. a batch was withdrawn: READY_FOR_DRAW → DRAFT. */
    RETURN_TO_DRAFT,

    /** The official randomisation moment: READY_FOR_DRAW → LOCKED. */
    LOCK,

    /** Open reveals once the commitment has been shown: LOCKED → LIVE. */
    OPEN_CEREMONY,

    /** All allocations revealed: LIVE → COMPLETED. */
    COMPLETE,

    /** Abandon with a recorded reason. Allowed from any non-terminal state. */
    CANCEL
}
