/*
 * An A/L batch of Rajapaksha Central College taking part in the tournament.
 *
 * `eligibility_status` is an administrative decision made before the lock and is the ONLY thing that
 * decides who enters the allocation. Live attendance — whether a leader is at the venue — is a
 * different fact with a different lifetime and lives on draw_participants. The check constraint here
 * exists partly to make that impossible to confuse: 'READY' and 'ABSENT' are not accepted values in
 * this column, so a well-meaning future change cannot quietly turn attendance into eligibility and
 * drop an absent batch out of the draw.
 */
CREATE TABLE batches
(
    id                 BIGINT IDENTITY (1,1) NOT NULL CONSTRAINT pk_batches PRIMARY KEY,
    event_id           BIGINT                NOT NULL,
    batch_year         INT                   NOT NULL,
    display_name       NVARCHAR(80)          NOT NULL,
    badge_url          NVARCHAR(400)         NULL,
    team_leader_name   NVARCHAR(120)         NULL,
    eligibility_status NVARCHAR(20)          NOT NULL,
    active             BIT                   NOT NULL CONSTRAINT df_batches_active DEFAULT 1,
    created_at         DATETIME2(3)          NOT NULL CONSTRAINT df_batches_created_at DEFAULT SYSUTCDATETIME(),
    updated_at         DATETIME2(3)          NOT NULL CONSTRAINT df_batches_updated_at DEFAULT SYSUTCDATETIME(),

    CONSTRAINT fk_batches_event FOREIGN KEY (event_id) REFERENCES events (id),
    CONSTRAINT uq_batches_event_year UNIQUE (event_id, batch_year),
    CONSTRAINT ck_batches_eligibility CHECK (eligibility_status IN ('ELIGIBLE', 'WITHDRAWN', 'DISQUALIFIED'))
);

CREATE INDEX ix_batches_event_active ON batches (event_id, active);
