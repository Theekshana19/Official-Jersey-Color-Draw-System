/*
 * An official jersey colour slot.
 *
 * Everything here is data the committee edits, including both artwork URLs. The twenty rows seeded
 * for development are placeholders; when the designer's official jerseys arrive their numbering
 * becomes authoritative and these rows are re-keyed to match. Nothing in the application hard-codes a
 * slot number to a colour.
 */
CREATE TABLE jersey_colours
(
    id                BIGINT IDENTITY (1,1) NOT NULL CONSTRAINT pk_jersey_colours PRIMARY KEY,
    event_id          BIGINT                NOT NULL,
    slot_number       INT                   NOT NULL,
    name              NVARCHAR(80)          NOT NULL,
    primary_hex       NVARCHAR(7)           NOT NULL,
    secondary_hex     NVARCHAR(7)           NOT NULL,
    accent_hex        NVARCHAR(7)           NOT NULL,
    front_artwork_url NVARCHAR(400)         NULL,
    back_artwork_url  NVARCHAR(400)         NULL,
    active            BIT                   NOT NULL CONSTRAINT df_jersey_colours_active DEFAULT 1,
    display_order     INT                   NOT NULL,
    created_at        DATETIME2(3)          NOT NULL CONSTRAINT df_jersey_colours_created_at DEFAULT SYSUTCDATETIME(),
    updated_at        DATETIME2(3)          NOT NULL CONSTRAINT df_jersey_colours_updated_at DEFAULT SYSUTCDATETIME(),

    CONSTRAINT fk_jersey_colours_event FOREIGN KEY (event_id) REFERENCES events (id),
    CONSTRAINT uq_jersey_colours_slot UNIQUE (event_id, slot_number),
    CONSTRAINT ck_jersey_colours_primary_hex CHECK (primary_hex LIKE '#[0-9A-Fa-f][0-9A-Fa-f][0-9A-Fa-f][0-9A-Fa-f][0-9A-Fa-f][0-9A-Fa-f]'),
    CONSTRAINT ck_jersey_colours_secondary_hex CHECK (secondary_hex LIKE '#[0-9A-Fa-f][0-9A-Fa-f][0-9A-Fa-f][0-9A-Fa-f][0-9A-Fa-f][0-9A-Fa-f]'),
    CONSTRAINT ck_jersey_colours_accent_hex CHECK (accent_hex LIKE '#[0-9A-Fa-f][0-9A-Fa-f][0-9A-Fa-f][0-9A-Fa-f][0-9A-Fa-f][0-9A-Fa-f]')
);

CREATE INDEX ix_jersey_colours_event_active ON jersey_colours (event_id, active, display_order);
