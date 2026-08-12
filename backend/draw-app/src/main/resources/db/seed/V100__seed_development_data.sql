/*
 * Development and test seed data.
 *
 * Deliberately in a separate Flyway location (classpath:db/seed) rather than in db/migration, so it
 * is impossible for this to reach a production database by accident. It is applied only when the
 * `local` or `test` profile adds that location — see application-local.properties and
 * application-test.properties. Numbered from V100 so it always follows the schema and never
 * interleaves with it.
 *
 * The batch years, colour slots and attendance split match the Phase 2 mock exactly (17 ready, 2 not
 * ready, 1 absent), so the React application behaves identically against this backend and against the
 * mock — which is what makes the two comparable while ApiDrawService is written.
 *
 * No team_sessions are seeded. Tokens are shown once when issued and only their hash is stored, so
 * there is no way to seed a usable token without also writing the plaintext into this file. The admin
 * issue-token endpoint is the supported path.
 *
 * Deliberately no `SET NOCOUNT ON` here, tempting though it is for quieter output. Flyway migrates on a
 * connection borrowed from the same Hikari pool the application uses, and NOCOUNT is a session setting
 * that survives the connection being returned. A pooled connection carrying NOCOUNT ON then breaks
 * every subsequent Hibernate insert into an IDENTITY table, because the driver gets a result set where
 * it expected an update count. That failure surfaces far from its cause, so the setting simply is not
 * used.
 */

INSERT INTO events (event_code, name, event_year, status)
VALUES ('RCC-LEGENDS-2026', 'RCC Legends Cricket League 2026', 2026, 'ACTIVE');
GO

DECLARE @event_id BIGINT = (SELECT id FROM events WHERE event_code = 'RCC-LEGENDS-2026');

INSERT INTO batches (event_id, batch_year, display_name, eligibility_status, active)
SELECT @event_id, batch_year, CONCAT(batch_year, ' A/L'), 'ELIGIBLE', 1
FROM (VALUES (1995), (1997), (1998), (1999), (2000), (2002), (2004), (2005), (2007), (2009),
             (2010), (2012), (2014), (2015), (2016), (2017), (2018), (2020), (2022), (2025)) AS y (batch_year);

INSERT INTO jersey_colours (event_id, slot_number, name, primary_hex, secondary_hex, accent_hex, active, display_order)
SELECT @event_id, slot_number, name, primary_hex, secondary_hex, accent_hex, 1, slot_number
FROM (VALUES (1, 'Royal Blue', '#1245A8', '#0B2A66', '#FFFFFF'),
             (2, 'Red', '#C4161C', '#7E0D11', '#FFFFFF'),
             (3, 'Emerald Green', '#0E8A5F', '#08573B', '#FFFFFF'),
             (4, 'Yellow', '#E8B008', '#A87C02', '#1A1206'),
             (5, 'Orange', '#E9701A', '#A44A08', '#FFFFFF'),
             (6, 'Navy Blue', '#152B57', '#0A1631', '#FFFFFF'),
             (7, 'Purple', '#6A1B9A', '#42115F', '#FFFFFF'),
             (8, 'Maroon', '#7B1029', '#4C0918', '#FFFFFF'),
             (9, 'Sky Blue', '#33A6E0', '#1C7AAB', '#08222E'),
             (10, 'Lime Green', '#8CC01F', '#5D8210', '#14200A'),
             (11, 'Teal', '#0E8C8C', '#075858', '#FFFFFF'),
             (12, 'Pink', '#D62366', '#94123F', '#FFFFFF'),
             (13, 'Gold', '#D19A16', '#96690A', '#1E1505'),
             (14, 'Turquoise', '#1FA0A8', '#116B73', '#04242A'),
             (15, 'Burgundy', '#6B1230', '#42081C', '#FFFFFF'),
             (16, 'Violet', '#6A2CA8', '#411A6B', '#FFFFFF'),
             (17, 'Black', '#141419', '#000000', '#FFFFFF'),
             (18, 'Silver', '#B9BEC6', '#868C95', '#15181D'),
             (19, 'Coral', '#E15A4C', '#A63528', '#FFFFFF'),
             (20, 'White', '#F2F3F5', '#C9CCD2', '#15181D')) AS c (slot_number, name, primary_hex, secondary_hex, accent_hex);

INSERT INTO draws (event_id, draw_code, status)
VALUES (@event_id, 'RCC-2026-001', 'DRAFT');

DECLARE @draw_id BIGINT = (SELECT id FROM draws WHERE draw_code = 'RCC-2026-001');

/*
 * Attendance for the rehearsal: everyone ready except 1998 and 2022 (not ready) and 2017 (absent).
 * All twenty are ELIGIBLE, so all twenty will be allocated — the split exists to demonstrate exactly
 * that.
 */
INSERT INTO draw_participants (draw_id, batch_id, attendance_status)
SELECT @draw_id,
       b.id,
       CASE
           WHEN b.batch_year IN (1998, 2022) THEN 'NOT_READY'
           WHEN b.batch_year = 2017 THEN 'ABSENT'
           ELSE 'READY'
           END
FROM batches b
WHERE b.event_id = @event_id
  AND b.active = 1;
GO
