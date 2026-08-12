/*
 * One official draw attempt. Append-only at the row level: a cancelled draw is never deleted or
 * reset, a replacement is a new row with the next draw_code (RCC-2026-001 cancelled, RCC-2026-002
 * created).
 *
 * `commitment_nonce` is a secret. It is written at lock time and must not leave the server through
 * any API until the draw reaches COMPLETED — until then it is the only thing preventing someone from
 * brute-forcing the twenty hidden allocations out of the published hash, since 20! is only about
 * 2^61. Redaction of this column is enforced in the DTO layer, and there is a test for it.
 *
 * `version` drives JPA optimistic locking. The lock transaction additionally takes a pessimistic row
 * lock, so two simultaneous lock requests serialise rather than race.
 */
CREATE TABLE draws
(
    id                  BIGINT IDENTITY (1,1) NOT NULL CONSTRAINT pk_draws PRIMARY KEY,
    event_id            BIGINT                NOT NULL,
    draw_code           NVARCHAR(40)          NOT NULL,
    status              NVARCHAR(20)          NOT NULL,
    algorithm_version   NVARCHAR(60)          NULL,
    commitment_hash     NVARCHAR(64)          NULL,
    commitment_nonce    NVARCHAR(64)          NULL,
    locked_at           DATETIME2(3)          NULL,
    started_at          DATETIME2(3)          NULL,
    completed_at        DATETIME2(3)          NULL,
    cancelled_at        DATETIME2(3)          NULL,
    cancellation_reason NVARCHAR(500)         NULL,
    version             BIGINT                NOT NULL CONSTRAINT df_draws_version DEFAULT 0,
    created_at          DATETIME2(3)          NOT NULL CONSTRAINT df_draws_created_at DEFAULT SYSUTCDATETIME(),

    CONSTRAINT fk_draws_event FOREIGN KEY (event_id) REFERENCES events (id),
    CONSTRAINT uq_draws_draw_code UNIQUE (draw_code),
    CONSTRAINT ck_draws_status CHECK (status IN ('DRAFT', 'READY_FOR_DRAW', 'LOCKED', 'LIVE', 'COMPLETED', 'CANCELLED'))
);

CREATE INDEX ix_draws_event_status ON draws (event_id, status);
