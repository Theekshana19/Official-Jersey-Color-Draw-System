package com.rcc.jerseydraw.draw.domain;

/**
 * How a batch's allocation came to be released.
 *
 * All three release a colour that already existed. None of them can produce one — the value is fixed
 * at lock time, and this enum only records who pressed the button.
 *
 * Recorded once and never overwritten: if a leader spins and an admin later re-triggers the same
 * batch, the method stays {@code LIVE_SPIN}, because that is what actually happened.
 */
public enum RevealMethod {

    /** The team's own device drove it. */
    LIVE_SPIN,

    /** An admin drove it for a team whose device or network failed. */
    ADMIN_ON_BEHALF,

    /** An admin released a never-present team's allocation at the end of the ceremony. */
    AUTO_REVEAL
}
