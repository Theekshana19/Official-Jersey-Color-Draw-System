package com.rcc.jerseydraw.draw.domain;

/**
 * Which category round a batch draws in, and which category a round allocates.
 *
 * <h2>No year rule lives here</h2>
 *
 * Deliberately just two names. The committee's current rule — 1992-2008 Senior, 2009-2025 Junior — is
 * seed data and the label on two convenience buttons; it is not encoded in any behaviour, on either side
 * of the wire. A batch's category is whatever the committee last stored for it, so moving 2008 to Junior
 * is a data change and not a release.
 *
 * <h2>Round order</h2>
 *
 * Senior draws first. That is ceremony order and nothing more: each round allocates from the full set of
 * active colours, so drawing first confers no statistical advantage whatsoever. Every batch in a round is
 * equally likely to receive any of that round's colours, and the pool resets between rounds — which is
 * what allows a Senior and a Junior to hold the same colour.
 */
public enum DrawCategory {

    SENIOR(1),
    JUNIOR(2);

    private final int roundOrder;

    DrawCategory(int roundOrder) {
        this.roundOrder = roundOrder;
    }

    public int roundOrder() {
        return roundOrder;
    }

    /** The round that must be complete before this one may be locked, or null for the first round. */
    public DrawCategory mustFollow() {
        return this == JUNIOR ? SENIOR : null;
    }
}
