/*
 * Append-only record of everything that happened to a draw.
 *
 * `payload_json` deliberately never contains an unrevealed colour. The audit trail has to be safe to
 * read during the ceremony — if it recorded what was allocated at lock time, it would become the
 * easiest place to look up a result before it was revealed. Lock records counts and the commitment
 * hash; a reveal records the colour only once that batch has revealed it.
 *
 * The no-update, no-delete triggers are in V9 with the other integrity rules. As with draw_allocations,
 * the key comes from a sequence because SQL Server forbids the OUTPUT clause — the driver's way of
 * reading back an IDENTITY value — on a table carrying enabled triggers.
 */
CREATE SEQUENCE seq_audit_events AS BIGINT START WITH 1 INCREMENT BY 1;

CREATE TABLE audit_events
(
    id          BIGINT                NOT NULL CONSTRAINT pk_audit_events PRIMARY KEY,
    draw_id     BIGINT                NULL,
    event_type  NVARCHAR(60)          NOT NULL,
    actor_type  NVARCHAR(20)          NOT NULL,
    actor_id    NVARCHAR(120)         NULL,
    entity_type NVARCHAR(60)          NULL,
    entity_id   BIGINT                NULL,
    payload_json NVARCHAR(MAX)        NULL,
    created_at  DATETIME2(3)          NOT NULL CONSTRAINT df_audit_events_created_at DEFAULT SYSUTCDATETIME(),

    CONSTRAINT fk_audit_events_draw FOREIGN KEY (draw_id) REFERENCES draws (id),
    CONSTRAINT ck_audit_events_actor_type CHECK (actor_type IN ('ADMIN', 'TEAM', 'SYSTEM'))
);

CREATE INDEX ix_audit_events_draw_created ON audit_events (draw_id, created_at);
