package com.rcc.jerseydraw.draw.domain;

/**
 * Audience-safe ceremony phase for one batch on the public live screen.
 *
 * Never carries a colour. Derived from attendance, reveal status, link issuance and live WebSocket presence.
 */
public enum PublicLivePhase {
    /** Marked absent by the committee. */
    ABSENT,
    /** Eligible, but no access link has been issued yet. */
    AWAITING_LINK,
    /** Admin generated a token; the leader has not opened it. */
    LINK_ISSUED,
    /** Browser identified over WebSocket; round rules do not yet allow a spin. */
    CONNECTED,
    /** Connected (or link opened) and waiting — e.g. Junior while Senior is live. */
    WAITING,
    /** Round is live and this batch may spin. */
    READY,
    /** Reveal accepted; wheel ceremony in progress. No colour on the public surface yet. */
    SPINNING,
    /** Result published. Colour may appear only in the revealed payload. */
    REVEALED,
    /** Had connected earlier; socket is gone. Allocation unchanged. */
    OFFLINE
}
