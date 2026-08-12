/*
 * The live event log, and the sequence numbers clients use to detect that they have missed something.
 *
 * Two reasons this is a table rather than a counter in memory:
 *
 * 1. Sequence numbers have to survive a backend restart. If they reset, every connected client would see
 *    the next event as older than what it already has and silently ignore it — the ceremony would appear
 *    to freeze while actually being fine.
 * 2. When something goes wrong on the night, "which events did the server think it sent, in what order,
 *    and when" is the first question. Answering it from a table beats reconstructing it from logs.
 *
 * This is emphatically not event sourcing. The current truth is still the draws, participants and
 * allocations tables; this is a delivery and diagnostics record that happens to be durable.
 */

ALTER TABLE draws
    ADD live_event_sequence BIGINT NOT NULL CONSTRAINT df_draws_live_event_sequence DEFAULT 0;
GO

CREATE SEQUENCE seq_draw_events AS BIGINT START WITH 1 INCREMENT BY 1;
GO

CREATE TABLE draw_events
(
    id              BIGINT        NOT NULL CONSTRAINT pk_draw_events PRIMARY KEY,
    draw_id         BIGINT        NOT NULL,
    sequence_number BIGINT        NOT NULL,
    event_id        NVARCHAR(40)  NOT NULL,
    event_type      NVARCHAR(60)  NOT NULL,
    payload_json    NVARCHAR(MAX) NULL,
    occurred_at     DATETIME2(3)  NOT NULL CONSTRAINT df_draw_events_occurred_at DEFAULT SYSUTCDATETIME(),

    CONSTRAINT fk_draw_events_draw FOREIGN KEY (draw_id) REFERENCES draws (id),
    /*
     * The guarantee clients rely on: within one draw, a sequence number identifies exactly one event.
     * Two events sharing a number would make gap detection meaningless.
     */
    CONSTRAINT uq_draw_events_draw_sequence UNIQUE (draw_id, sequence_number),
    CONSTRAINT uq_draw_events_event_id UNIQUE (event_id)
);
GO

CREATE INDEX ix_draw_events_draw_sequence ON draw_events (draw_id, sequence_number);
GO

/* Append-only, for the same reason as audit_events: a delivery record that can be rewritten is not one. */
CREATE TRIGGER tr_draw_events_append_only
    ON draw_events
    INSTEAD OF UPDATE, DELETE
    AS
BEGIN
    SET NOCOUNT ON;
    THROW 50003, 'draw_events rows are append-only: they cannot be updated or deleted.', 1;
END
GO
