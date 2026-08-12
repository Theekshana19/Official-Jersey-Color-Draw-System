/*
 * A batch's participation in one draw, and the place live attendance lives.
 *
 * Attendance changes throughout the evening and keeps changing after the lock — a leader stuck in
 * traffic can still be marked ready and reveal normally. It has no bearing on allocation.
 *
 * `included_in_allocation` and the snapshot columns are written during the lock transaction. They
 * record the frozen decision: this is the exact participant list, under these exact names, that the
 * allocation was made against. Editing a batch afterwards cannot rewrite what the draw actually ran
 * on.
 */
CREATE TABLE draw_participants
(
    id                     BIGINT IDENTITY (1,1) NOT NULL CONSTRAINT pk_draw_participants PRIMARY KEY,
    draw_id                BIGINT                NOT NULL,
    batch_id               BIGINT                NOT NULL,
    attendance_status      NVARCHAR(20)          NOT NULL,
    reveal_status          NVARCHAR(20)          NOT NULL CONSTRAINT df_draw_participants_reveal DEFAULT 'UNREVEALED',
    reveal_method          NVARCHAR(20)          NULL,
    included_in_allocation BIT                   NOT NULL CONSTRAINT df_draw_participants_included DEFAULT 0,
    snapshot_display_name  NVARCHAR(80)          NULL,
    snapshot_eligibility   NVARCHAR(20)          NULL,
    ready_at               DATETIME2(3)          NULL,
    revealed_at            DATETIME2(3)          NULL,
    version                BIGINT                NOT NULL CONSTRAINT df_draw_participants_version DEFAULT 0,
    created_at             DATETIME2(3)          NOT NULL CONSTRAINT df_draw_participants_created_at DEFAULT SYSUTCDATETIME(),

    CONSTRAINT fk_draw_participants_draw FOREIGN KEY (draw_id) REFERENCES draws (id),
    CONSTRAINT fk_draw_participants_batch FOREIGN KEY (batch_id) REFERENCES batches (id),
    CONSTRAINT uq_draw_participants_draw_batch UNIQUE (draw_id, batch_id),
    CONSTRAINT ck_draw_participants_attendance CHECK (attendance_status IN ('READY', 'NOT_READY', 'ABSENT')),
    CONSTRAINT ck_draw_participants_reveal CHECK (reveal_status IN ('UNREVEALED', 'REVEALING', 'REVEALED')),
    CONSTRAINT ck_draw_participants_method CHECK (reveal_method IS NULL OR reveal_method IN ('LIVE_SPIN', 'ADMIN_ON_BEHALF', 'AUTO_REVEAL')),
    /* A reveal method and timestamp exist together, or not at all. */
    CONSTRAINT ck_draw_participants_reveal_pairing CHECK (
        (reveal_status = 'UNREVEALED' AND reveal_method IS NULL AND revealed_at IS NULL)
            OR (reveal_status <> 'UNREVEALED' AND reveal_method IS NOT NULL AND revealed_at IS NOT NULL)
        )
);

CREATE INDEX ix_draw_participants_draw_reveal ON draw_participants (draw_id, reveal_status);
