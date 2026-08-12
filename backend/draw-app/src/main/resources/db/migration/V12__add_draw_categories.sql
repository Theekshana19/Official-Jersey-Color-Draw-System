/*
 * Senior / Junior category rounds.
 *
 * A category round is a draw. Each round is its own row in `draws`, both belonging to one event, which
 * is why this migration adds two columns and one constraint rather than a new allocation table:
 *
 *   events
 *     ├── draws  category=SENIOR  round_order=1   → own commitment, own allocations
 *     └── draws  category=JUNIOR  round_order=2   → own commitment, own allocations
 *
 * The uniqueness boundary asked for in the requirement therefore already exists. `draw_allocations`
 * carries UNIQUE(draw_id, batch_id) and UNIQUE(draw_id, colour_id) from V9, and because draw_id *is*
 * the round, those two indexes now mean exactly "one colour per batch and one batch per colour within
 * a category" — so a Senior and a Junior may hold colour #01 while two Seniors may not, with no
 * conditional logic anywhere and no change to the allocation table.
 *
 * Not migrating `draw_allocations` is deliberate beyond convenience: it is protected by an
 * INSTEAD OF UPDATE, DELETE trigger, and moving its rows would mean disabling the immutability
 * guarantee on the one table whose immutability is the central claim of the system.
 *
 * See docs/04-category-rounds.md for the full reasoning, including why the frozen
 * RCC-COMMITMENT-V1 canonical form (which commits to `drawId=`) rules out two rounds sharing a draw.
 */

/* ---------------------------------------------------------------- batch category membership */

/*
 * Which category a batch draws in.
 *
 * Nullable by design: a batch that has not been categorised yet is a validation failure the committee
 * must resolve before locking, not a silent default. A NOT NULL column with a default would hide
 * exactly the mistake the category validation exists to catch.
 */
ALTER TABLE batches
    ADD draw_category NVARCHAR(10) NULL;
GO

ALTER TABLE batches
    ADD CONSTRAINT ck_batches_draw_category CHECK (draw_category IS NULL OR draw_category IN ('SENIOR', 'JUNIOR'));
GO

/*
 * Seed the current committee rule: 1992-2008 Senior, 2009-2025 Junior.
 *
 * Data, not logic. Nothing in the application reads these bounds — they exist here so the development
 * database starts in a sensible state, and on two convenience buttons in the admin UI. The committee can
 * move any batch across the boundary until that category's round is locked.
 */
UPDATE batches
SET draw_category = CASE WHEN batch_year <= 2008 THEN 'SENIOR' ELSE 'JUNIOR' END
WHERE draw_category IS NULL;
GO

CREATE INDEX ix_batches_event_category ON batches (event_id, draw_category);
GO

/* ---------------------------------------------------------------- rounds */

/*
 * Which category this draw allocates, and where it sits in the ceremony order.
 *
 * Nullable `category` keeps every draw that already exists valid: the pre-category draws in a
 * development database (RCC-2026-001 and friends) stay readable exactly as they were rather than being
 * retrospectively relabelled as something they were not.
 */
ALTER TABLE draws
    ADD category NVARCHAR(10) NULL,
        round_order INT NULL;
GO

ALTER TABLE draws
    ADD CONSTRAINT ck_draws_category CHECK (category IS NULL OR category IN ('SENIOR', 'JUNIOR'));
GO

/* Senior is round 1, Junior is round 2. The order is data so the projector can label rounds from it. */
ALTER TABLE draws
    ADD CONSTRAINT ck_draws_round_order CHECK (round_order IS NULL OR round_order IN (1, 2));
GO

/*
 * One round per category per event.
 *
 * A filtered unique index rather than a table constraint, so the legacy uncategorised draws — which all
 * have NULL category — are exempt. Without this an operator could create a second Senior round after the
 * first was locked, and the ceremony would have two conflicting Senior commitments.
 */
CREATE UNIQUE INDEX uq_draws_event_category
    ON draws (event_id, category)
    WHERE category IS NOT NULL;
GO
