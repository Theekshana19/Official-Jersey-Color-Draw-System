package com.rcc.jerseydraw.live;

/**
 * The live events a draw can emit.
 *
 * Every one of these is a notification that something already happened and was already committed. None of
 * them carries an instruction, and no client action is authorised by receiving one — commands go over
 * authenticated REST and always will. That separation is what keeps a lost or duplicated frame from being
 * able to change the outcome of the ceremony.
 */
public enum DrawEventType {

    /** The draw moved between lifecycle states. Carries the new status and current counts. */
    DRAW_STATE_CHANGED,

    /** A batch's live attendance changed. Carries the batch and the recomputed counts. */
    TEAM_ATTENDANCE_CHANGED,

    /**
     * Admin issued (or re-issued) a team access link.
     *
     * Presence only — no colour. Distinguishes "link printed" from "leader actually opened the page".
     */
    TEAM_LINK_ISSUED,

    /** A team's device connected and identified itself with its token. */
    TEAM_CONNECTED,

    /**
     * A team's device dropped.
     *
     * Presence only, and it changes nothing about the draw: an allocation is already fixed, so a leader whose
     * phone died still owns their colour. The public screen needs this so a batch that goes offline reads as
     * offline rather than silently staying "connected" for the rest of the evening.
     */
    TEAM_DISCONNECTED,

    /** The official randomisation happened. Carries counts and the commitment — never an allocation. */
    DRAW_LOCKED,

    /** Reveals are now accepted. */
    CEREMONY_OPENED,

    /**
     * A team's result has been released to that team and its wheel is spinning.
     *
     * Deliberately carries no colour. The projector uses this to show "Now drawing", and the audience must
     * not learn the answer several seconds before the wheel stops.
     */
    TEAM_REVEAL_STARTED,

    /** A team's presentation finished. This is the first event that may carry a colour, and only that team's. */
    TEAM_REVEALED,

    /** A round finished: every allocation in it has been revealed. */
    DRAW_COMPLETED,

    DRAW_CANCELLED,

    /**
     * The next category round may now be locked.
     *
     * Emitted after a round completes, when a later round exists and is waiting on it. Purely a hint for the
     * admin screen to enable its button: the ordering rule is re-checked inside the lock transaction, so
     * missing this event costs a refresh and never an out-of-order draw. Deliberately does not lock anything
     * — starting the Junior draw stays a decision the committee makes.
     */
    NEXT_ROUND_AVAILABLE,

    /** Every category round of the event is complete. The ceremony is over. */
    CEREMONY_COMPLETED
}
