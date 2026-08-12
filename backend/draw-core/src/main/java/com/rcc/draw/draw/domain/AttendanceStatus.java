package com.rcc.draw.draw.domain;

/**
 * Live, mutable fact about whether a batch's leader is present and able to drive their own
 * reveal right now.
 *
 * <p>Attendance has <strong>no influence whatsoever</strong> on allocation (INV-4). It only
 * gates whether that team's own device may trigger the reveal at this moment. An admin can
 * always reveal on a team's behalf, and a never-present team's allocation is released at the
 * end of the ceremony.
 *
 * <p>This is intentionally a separate type from {@link ParticipationStatus}. Collapsing the
 * two — or deriving one from the other — reintroduces the bug where a leader stuck in traffic
 * silently loses their colour.
 */
public enum AttendanceStatus {

    /** Connected and able to spin. */
    READY,

    /** Known to be coming, or connected but not yet confirmed. Allocated, cannot self-reveal. */
    NOT_READY,

    /** Not present. Allocated, cannot self-reveal. */
    ABSENT;

    /** Whether this team's <em>own device</em> may trigger its reveal. */
    public boolean canSelfReveal() {
        return this == READY;
    }
}
