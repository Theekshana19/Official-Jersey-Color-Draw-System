package com.rcc.jerseydraw.draw.domain;

/**
 * How far a batch has got through revealing its allocation.
 *
 * The middle state is what separates "this team's result is now permanent" from "the room has seen
 * it". A batch enters {@code REVEALING} the instant the server hands its colour over, which is
 * irreversible; it reaches {@code REVEALED} only when the presentation finishes, and that is what
 * publishes to the projector. Without the split, the results wall would spoil each reveal several
 * seconds before the wheel stopped.
 */
public enum RevealStatus {

    UNREVEALED,
    REVEALING,
    REVEALED;

    /** True once the colour has been released to the team and can never change. */
    public boolean isReleased() {
        return this != UNREVEALED;
    }

    /** True once the result may appear on public surfaces. */
    public boolean isPublic() {
        return this == REVEALED;
    }
}
