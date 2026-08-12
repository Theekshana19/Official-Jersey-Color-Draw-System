/*
 * The integrity rules for a locked draw, gathered in one place.
 *
 * These are the last line of defence. The allocation engine self-checks its bijection, the lock
 * service verifies it again before committing, and the API exposes no operation that could alter an
 * allocation — but all three of those are code, and code changes. These constraints hold even if a
 * future bug, a migration, or someone with a SQL console tries to do otherwise.
 */

/* One colour per batch, one batch per colour, within a draw. INV-1 and INV-2. */
CREATE UNIQUE INDEX uq_draw_allocations_draw_batch ON draw_allocations (draw_id, batch_id);
GO

CREATE UNIQUE INDEX uq_draw_allocations_draw_colour ON draw_allocations (draw_id, colour_id);
GO

/*
 * Allocations are insert-once.
 *
 * There is no legitimate reason to update or delete one: reveal progress lives on
 * draw_participants, and a draw that must be abandoned is CANCELLED with its allocations left
 * intact as the record of what was drawn. So the write paths are simply closed.
 *
 * Tests that need to reset the database disable this trigger around their cleanup, which is the only
 * place in the codebase that touches it.
 */
CREATE TRIGGER tr_draw_allocations_immutable
    ON draw_allocations
    INSTEAD OF UPDATE, DELETE
    AS
BEGIN
    SET NOCOUNT ON;
    THROW 50001, 'draw_allocations rows are immutable: an official allocation cannot be updated or deleted.', 1;
END
GO

/* Audit history is append-only for the same reason: a record that can be rewritten is not a record. */
CREATE TRIGGER tr_audit_events_append_only
    ON audit_events
    INSTEAD OF UPDATE, DELETE
    AS
BEGIN
    SET NOCOUNT ON;
    THROW 50002, 'audit_events rows are append-only: they cannot be updated or deleted.', 1;
END
GO

/*
 * A locked draw must carry its commitment, and an unlocked one must not pretend to.
 *
 * This closes the gap where a draw could reach LOCKED with a null hash — which would leave the
 * ceremony with nothing to publish and nothing to verify against afterwards.
 */
ALTER TABLE draws
    ADD CONSTRAINT ck_draws_commitment_present CHECK (
        (status IN ('DRAFT', 'READY_FOR_DRAW', 'CANCELLED'))
            OR (status IN ('LOCKED', 'LIVE', 'COMPLETED')
                AND commitment_hash IS NOT NULL
                AND commitment_nonce IS NOT NULL
                AND algorithm_version IS NOT NULL
                AND locked_at IS NOT NULL)
        );
GO

/* A cancellation without a recorded reason is not an explanation. */
ALTER TABLE draws
    ADD CONSTRAINT ck_draws_cancellation_reason CHECK (
        status <> 'CANCELLED' OR (cancellation_reason IS NOT NULL AND cancelled_at IS NOT NULL)
        );
GO
