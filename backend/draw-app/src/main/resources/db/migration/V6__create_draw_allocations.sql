/*
 * The result. One row per batch, written once inside the lock transaction, never again.
 *
 * There is no `updated_at`, no version column and no status column, because nothing about a row here
 * is ever meant to change. Reveal progress lives on draw_participants precisely so that revealing
 * does not require touching an allocation.
 *
 * The two unique constraints that make a rigged or buggy draw impossible are added in V9 alongside
 * the immutability triggers, so the integrity rules read together in one file.
 *
 * The primary key comes from a sequence rather than an IDENTITY column, and that is a consequence of
 * the immutability trigger added in V9: SQL Server forbids the OUTPUT clause on a table with enabled
 * triggers, and OUTPUT is how the JDBC driver reads back an IDENTITY value. A sequence sidesteps that
 * without giving up the trigger — which is the right trade, because the trigger is the guarantee and
 * the key generation strategy is an implementation detail.
 */
CREATE SEQUENCE seq_draw_allocations AS BIGINT START WITH 1 INCREMENT BY 1;

CREATE TABLE draw_allocations
(
    id         BIGINT                NOT NULL CONSTRAINT pk_draw_allocations PRIMARY KEY,
    draw_id    BIGINT                NOT NULL,
    batch_id   BIGINT                NOT NULL,
    colour_id  BIGINT                NOT NULL,
    created_at DATETIME2(3)          NOT NULL CONSTRAINT df_draw_allocations_created_at DEFAULT SYSUTCDATETIME(),

    CONSTRAINT fk_draw_allocations_draw FOREIGN KEY (draw_id) REFERENCES draws (id),
    CONSTRAINT fk_draw_allocations_batch FOREIGN KEY (batch_id) REFERENCES batches (id),
    CONSTRAINT fk_draw_allocations_colour FOREIGN KEY (colour_id) REFERENCES jersey_colours (id)
);
