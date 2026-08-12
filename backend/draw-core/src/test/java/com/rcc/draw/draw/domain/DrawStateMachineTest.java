package com.rcc.draw.draw.domain;

import com.rcc.draw.draw.domain.DrawStateMachine.TransitionContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DrawStateMachineTest {

    @Test
    void theHappyPathRunsDraftToCompleted() {
        DrawStatus status = DrawStatus.DRAFT;

        status = DrawStateMachine.apply(status, DrawAction.MARK_READY_FOR_DRAW,
                TransitionContext.validated(true));
        assertEquals(DrawStatus.READY_FOR_DRAW, status);

        status = DrawStateMachine.apply(status, DrawAction.LOCK, TransitionContext.validated(true));
        assertEquals(DrawStatus.LOCKED, status);

        status = DrawStateMachine.apply(status, DrawAction.OPEN_CEREMONY,
                TransitionContext.progress(20, 0));
        assertEquals(DrawStatus.LIVE, status);

        status = DrawStateMachine.apply(status, DrawAction.COMPLETE,
                TransitionContext.progress(20, 20));
        assertEquals(DrawStatus.COMPLETED, status);
        assertTrue(status.isTerminal());
    }

    @Test
    @DisplayName("A withdrawal after validation passed sends the draw back to DRAFT")
    void validationBreakingReturnsToDraft() {
        DrawStatus status = DrawStateMachine.apply(DrawStatus.READY_FOR_DRAW,
                DrawAction.RETURN_TO_DRAFT, TransitionContext.validated(false));
        assertEquals(DrawStatus.DRAFT, status);
    }

    @Test
    @DisplayName("Locking re-checks validation rather than trusting the last screen render")
    void lockingRequiresValidationToStillPass() {
        DrawValidationException e = assertThrows(DrawValidationException.class,
                () -> DrawStateMachine.apply(DrawStatus.READY_FOR_DRAW, DrawAction.LOCK,
                        TransitionContext.validated(false)));
        assertEquals("V-0", e.ruleId());
    }

    @Test
    void markingReadyRequiresValidationToPass() {
        assertThrows(DrawValidationException.class,
                () -> DrawStateMachine.apply(DrawStatus.DRAFT, DrawAction.MARK_READY_FOR_DRAW,
                        TransitionContext.validated(false)));
    }

    @Test
    @DisplayName("A draw cannot complete while any allocation is still unrevealed")
    void completingRequiresEveryAllocationRevealed() {
        DrawTransitionException e = assertThrows(DrawTransitionException.class,
                () -> DrawStateMachine.apply(DrawStatus.LIVE, DrawAction.COMPLETE,
                        TransitionContext.progress(20, 19)));
        assertTrue(e.getMessage().contains("19 of 20"));
    }

    @Test
    void completingADrawWithNoAllocationsIsRejected() {
        assertThrows(DrawTransitionException.class,
                () -> DrawStateMachine.apply(DrawStatus.LIVE, DrawAction.COMPLETE,
                        TransitionContext.progress(0, 0)));
    }

    @Test
    void cancellingRequiresARecordedReason() {
        assertThrows(DrawTransitionException.class,
                () -> DrawStateMachine.apply(DrawStatus.LIVE, DrawAction.CANCEL,
                        TransitionContext.cancellation("   ")));

        assertEquals(DrawStatus.CANCELLED, DrawStateMachine.apply(DrawStatus.LIVE, DrawAction.CANCEL,
                TransitionContext.cancellation("Critical technical failure")));
    }

    @Test
    void cancellationIsAvailableFromEveryNonTerminalState() {
        for (DrawStatus status : DrawStatus.values()) {
            if (status.isTerminal()) {
                continue;
            }
            assertEquals(DrawStatus.CANCELLED,
                    DrawStateMachine.apply(status, DrawAction.CANCEL,
                            TransitionContext.cancellation("Venue power failure")),
                    "should be cancellable from " + status);
        }
    }

    @Test
    @DisplayName("Terminal states reject every action")
    void terminalStatesAreFinal() {
        for (DrawStatus terminal : new DrawStatus[]{DrawStatus.COMPLETED, DrawStatus.CANCELLED}) {
            assertTrue(DrawStateMachine.allowedActions(terminal).isEmpty());
            for (DrawAction action : DrawAction.values()) {
                assertThrows(DrawTransitionException.class,
                        () -> DrawStateMachine.apply(terminal, action,
                                TransitionContext.cancellation("anything")),
                        terminal + " should reject " + action);
            }
        }
    }

    @Test
    @DisplayName("A locked draw cannot be reopened for editing or re-validated back to DRAFT")
    void lockedDrawsCannotGoBackwards() {
        assertFalse(DrawStateMachine.allows(DrawStatus.LOCKED, DrawAction.RETURN_TO_DRAFT));
        assertFalse(DrawStateMachine.allows(DrawStatus.LOCKED, DrawAction.MARK_READY_FOR_DRAW));
        assertFalse(DrawStateMachine.allows(DrawStatus.LIVE, DrawAction.LOCK),
                "a second lock would mean a second randomisation");
        assertFalse(DrawStateMachine.allows(DrawStatus.LOCKED, DrawAction.LOCK));
    }

    @Test
    @DisplayName("Reveals only open through the explicit OPEN_CEREMONY step")
    void ceremonyOpensOnlyFromLocked() {
        assertTrue(DrawStateMachine.allows(DrawStatus.LOCKED, DrawAction.OPEN_CEREMONY));
        assertFalse(DrawStateMachine.allows(DrawStatus.DRAFT, DrawAction.OPEN_CEREMONY));
        assertFalse(DrawStateMachine.allows(DrawStatus.READY_FOR_DRAW, DrawAction.OPEN_CEREMONY));
        assertFalse(DrawStateMachine.allows(DrawStatus.LIVE, DrawAction.OPEN_CEREMONY));
    }

    @Test
    void allocationsExistFromLockOnwards() {
        assertFalse(DrawStatus.DRAFT.hasAllocations());
        assertFalse(DrawStatus.READY_FOR_DRAW.hasAllocations());
        assertTrue(DrawStatus.LOCKED.hasAllocations());
        assertTrue(DrawStatus.LIVE.hasAllocations());
        assertTrue(DrawStatus.COMPLETED.hasAllocations());
        assertFalse(DrawStatus.CANCELLED.hasAllocations());
    }

    @Test
    @DisplayName("Attendance never gates allocation; only self-reveal")
    void attendanceOnlyControlsSelfReveal() {
        assertTrue(AttendanceStatus.READY.canSelfReveal());
        assertFalse(AttendanceStatus.NOT_READY.canSelfReveal());
        assertFalse(AttendanceStatus.ABSENT.canSelfReveal());

        // Participation is the only thing that decides inclusion (INV-4).
        assertTrue(ParticipationStatus.ELIGIBLE.entersAllocation());
        assertFalse(ParticipationStatus.WITHDRAWN.entersAllocation());
        assertFalse(ParticipationStatus.DISQUALIFIED.entersAllocation());
    }
}
