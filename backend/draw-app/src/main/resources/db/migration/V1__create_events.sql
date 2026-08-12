/*
 * The tournament. One row for RCC Legends Cricket League 2026.
 *
 * A note that applies to every table in this schema: timestamps are DATETIME2(3) — millisecond
 * precision — not the DATETIME2(7) default. This is deliberate and load-bearing. The published
 * commitment hashes `locked_at` at millisecond precision, so if the column kept microseconds, a
 * value re-read after a restart would serialise differently from the one that was hashed and
 * verification would fail. Three digits in the column and truncation to milliseconds in Java make
 * the round trip exact.
 */
CREATE TABLE events
(
    id          BIGINT IDENTITY (1,1) NOT NULL CONSTRAINT pk_events PRIMARY KEY,
    event_code  NVARCHAR(40)          NOT NULL,
    name        NVARCHAR(200)         NOT NULL,
    event_year  INT                   NOT NULL,
    status      NVARCHAR(20)          NOT NULL,
    created_at  DATETIME2(3)          NOT NULL CONSTRAINT df_events_created_at DEFAULT SYSUTCDATETIME(),
    updated_at  DATETIME2(3)          NOT NULL CONSTRAINT df_events_updated_at DEFAULT SYSUTCDATETIME(),

    CONSTRAINT uq_events_event_code UNIQUE (event_code),
    CONSTRAINT ck_events_status CHECK (status IN ('ACTIVE', 'ARCHIVED'))
);
