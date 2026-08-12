package com.rcc.draw.draw.domain;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Pure transition table for a draw, with guards. See docs/00-domain-model.md §4.
 *
 * <p>Keeping this out of the service layer means the legal shape of the ceremony is stated once,
 * in one file, and can be tested exhaustively — every (state, action) pair, including all the
 * illegal ones.
 */
public final class DrawStateMachine {

    /**
     * Facts the guards need. Supplied by the caller from the current transaction rather than
     * fetched here, so this class stays free of persistence.
     *
     * @param validationPassed  all {@code V-*} rules currently pass
     * @param allocationCount   allocations that exist for this draw
     * @param revealedCount     allocations already revealed
     * @param cancellationReason required for {@link DrawAction#CANCEL}, otherwise ignored
     */
    public record TransitionContext(
            boolean validationPassed,
            int allocationCount,
            int revealedCount,
            String cancellationReason) {

        public static TransitionContext validated(boolean validationPassed) {
            return new TransitionContext(validationPassed, 0, 0, null);
        }

        public static TransitionContext progress(int allocationCount, int revealedCount) {
            return new TransitionContext(true, allocationCount, revealedCount, null);
        }

        public static TransitionContext cancellation(String reason) {
            return new TransitionContext(false, 0, 0, reason);
        }
    }

    private static final Map<DrawStatus, Set<DrawAction>> ALLOWED = new EnumMap<>(DrawStatus.class);

    static {
        ALLOWED.put(DrawStatus.DRAFT,
                EnumSet.of(DrawAction.MARK_READY_FOR_DRAW, DrawAction.CANCEL));
        ALLOWED.put(DrawStatus.READY_FOR_DRAW,
                EnumSet.of(DrawAction.RETURN_TO_DRAFT, DrawAction.LOCK, DrawAction.CANCEL));
        ALLOWED.put(DrawStatus.LOCKED,
                EnumSet.of(DrawAction.OPEN_CEREMONY, DrawAction.CANCEL));
        ALLOWED.put(DrawStatus.LIVE,
                EnumSet.of(DrawAction.COMPLETE, DrawAction.CANCEL));
        ALLOWED.put(DrawStatus.COMPLETED, EnumSet.noneOf(DrawAction.class));
        ALLOWED.put(DrawStatus.CANCELLED, EnumSet.noneOf(DrawAction.class));
    }

    private DrawStateMachine() {
    }

    /**
     * Whether the action is structurally permitted from this state, ignoring guards. Used by the
     * API layer to decide which controls to expose; {@link #apply} is what actually authorises.
     */
    public static boolean allows(DrawStatus from, DrawAction action) {
        return ALLOWED.getOrDefault(from, EnumSet.noneOf(DrawAction.class)).contains(action);
    }

    public static Set<DrawAction> allowedActions(DrawStatus from) {
        return EnumSet.copyOf(ALLOWED.getOrDefault(from, EnumSet.noneOf(DrawAction.class)));
    }

    /**
     * Applies an action and returns the resulting state, or throws if the transition or its guard
     * is not satisfied.
     */
    public static DrawStatus apply(DrawStatus from, DrawAction action, TransitionContext ctx) {
        if (from == null || action == null || ctx == null) {
            throw new IllegalArgumentException("State, action and context are all required.");
        }
        if (from.isTerminal()) {
            throw new DrawTransitionException(from, action,
                    "Draw is " + from + "; it is terminal and cannot be changed.");
        }
        if (!allows(from, action)) {
            throw new DrawTransitionException(from, action,
                    "Cannot " + action + " a draw in state " + from + ".");
        }

        return switch (action) {
            case MARK_READY_FOR_DRAW -> {
                if (!ctx.validationPassed()) {
                    throw new DrawValidationException("V-0",
                            "Cannot mark ready for draw while validation is failing.");
                }
                yield DrawStatus.READY_FOR_DRAW;
            }
            case RETURN_TO_DRAFT -> DrawStatus.DRAFT;
            case LOCK -> {
                // Re-checked here, not merely when the admin screen last rendered.
                if (!ctx.validationPassed()) {
                    throw new DrawValidationException("V-0",
                            "Validation no longer passes; the draw cannot be locked.");
                }
                yield DrawStatus.LOCKED;
            }
            case OPEN_CEREMONY -> DrawStatus.LIVE;
            case COMPLETE -> {
                if (ctx.allocationCount() <= 0) {
                    throw new DrawTransitionException(from, action,
                            "Cannot complete a draw with no allocations.");
                }
                if (ctx.revealedCount() != ctx.allocationCount()) {
                    throw new DrawTransitionException(from, action,
                            "Cannot complete: " + ctx.revealedCount() + " of "
                                    + ctx.allocationCount() + " allocations revealed.");
                }
                yield DrawStatus.COMPLETED;
            }
            case CANCEL -> {
                String reason = ctx.cancellationReason();
                if (reason == null || reason.isBlank()) {
                    throw new DrawTransitionException(from, action,
                            "Cancelling an official draw requires a recorded reason.");
                }
                yield DrawStatus.CANCELLED;
            }
        };
    }
}
