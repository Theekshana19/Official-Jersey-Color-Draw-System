/*
 * A team leader's access credential and the device currently holding it.
 *
 * Only the SHA-256 hash of the token is stored. The token itself is generated once, shown once in the
 * QR link, and cannot be recovered from this table — so a copy of the database does not hand anyone
 * the ability to reveal on a batch's behalf.
 *
 * `uq_team_sessions_token_hash` matters as much as the FKs: it means a token identifies exactly one
 * (draw, batch) pair, so authorisation is a lookup rather than a comparison the caller can influence.
 */
CREATE TABLE team_sessions
(
    id                BIGINT IDENTITY (1,1) NOT NULL CONSTRAINT pk_team_sessions PRIMARY KEY,
    draw_id           BIGINT                NOT NULL,
    batch_id          BIGINT                NOT NULL,
    token_hash        NVARCHAR(64)          NOT NULL,
    device_session_id NVARCHAR(64)          NULL,
    active            BIT                   NOT NULL CONSTRAINT df_team_sessions_active DEFAULT 1,
    created_at        DATETIME2(3)          NOT NULL CONSTRAINT df_team_sessions_created_at DEFAULT SYSUTCDATETIME(),
    last_seen_at      DATETIME2(3)          NULL,
    revoked_at        DATETIME2(3)          NULL,

    CONSTRAINT fk_team_sessions_draw FOREIGN KEY (draw_id) REFERENCES draws (id),
    CONSTRAINT fk_team_sessions_batch FOREIGN KEY (batch_id) REFERENCES batches (id),
    CONSTRAINT uq_team_sessions_token_hash UNIQUE (token_hash),
    CONSTRAINT uq_team_sessions_draw_batch UNIQUE (draw_id, batch_id)
);

CREATE INDEX ix_team_sessions_draw_active ON team_sessions (draw_id, active);
