package com.rcc.draw.draw.domain;

/** An action was attempted that the draw's current state does not permit. */
public class DrawTransitionException extends RuntimeException {

    private final DrawStatus from;
    private final DrawAction action;

    public DrawTransitionException(DrawStatus from, DrawAction action, String message) {
        super(message);
        this.from = from;
        this.action = action;
    }

    public DrawStatus from() {
        return from;
    }

    public DrawAction action() {
        return action;
    }
}
