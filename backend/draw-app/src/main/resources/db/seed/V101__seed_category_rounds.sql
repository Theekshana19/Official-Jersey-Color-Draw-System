/*
 * Development and test seed for the two category rounds.
 *
 * Separate from V100 because V100 has already been applied to the development database and to every
 * developer's test database; an applied migration is a historical fact and is never edited.
 *
 * V100's `RCC-2026-001` is left exactly as it was — an uncategorised draw over all twenty batches. It
 * is what the Phase 3-5 suites exercise, and the category work must not rewrite the fixture those
 * tests were verified against. The two rounds below are additional:
 *
 *   RCC-2026-001-S   SENIOR   round 1   batches 1992-2008
 *   RCC-2026-001-J   JUNIOR   round 2   batches 2009-2025
 *
 * Both start at DRAFT. Participants are seeded per round, limited to that round's category, because
 * attendance is recorded against a round before it locks — a leader can be marked ready long before the
 * committee locks anything, and the Senior round must not carry rows for Junior batches.
 *
 * Attendance mirrors V100's split so the two fixtures behave alike: 1998 and 2022 not ready, 2017
 * absent, everyone else ready.
 */

/*
 * Categorise the seeded batches.
 *
 * V12's backfill cannot do this. Flyway applies schema before seed, so on a database built from scratch —
 * which is every test run — V12's UPDATE runs while `batches` is still empty and the rows the seed inserts
 * afterwards arrive with a NULL category. V12 backfills a database that already has batches; this
 * categorises the ones the seed itself creates. Both are needed, and neither is redundant.
 */
UPDATE b
SET b.draw_category = CASE WHEN b.batch_year <= 2008 THEN 'SENIOR' ELSE 'JUNIOR' END
FROM batches b
         JOIN events e ON e.id = b.event_id
WHERE e.event_code = 'RCC-LEGENDS-2026'
  AND b.draw_category IS NULL;
GO

DECLARE @event_id BIGINT = (SELECT id FROM events WHERE event_code = 'RCC-LEGENDS-2026');

INSERT INTO draws (event_id, draw_code, status, category, round_order)
VALUES (@event_id, 'RCC-2026-001-S', 'DRAFT', 'SENIOR', 1),
       (@event_id, 'RCC-2026-001-J', 'DRAFT', 'JUNIOR', 2);
GO

DECLARE @event_id BIGINT = (SELECT id FROM events WHERE event_code = 'RCC-LEGENDS-2026');

INSERT INTO draw_participants (draw_id, batch_id, attendance_status)
SELECT d.id,
       b.id,
       CASE
           WHEN b.batch_year IN (1998, 2022) THEN 'NOT_READY'
           WHEN b.batch_year = 2017 THEN 'ABSENT'
           ELSE 'READY'
           END
FROM draws d
         JOIN batches b
              ON b.event_id = d.event_id
                  AND b.active = 1
                  AND b.draw_category = d.category
WHERE d.event_id = @event_id
  AND d.draw_code IN ('RCC-2026-001-S', 'RCC-2026-001-J');
GO
