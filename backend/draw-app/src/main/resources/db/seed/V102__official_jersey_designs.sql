/*
 * The twenty official Draco designs: names, colours and artwork, applied to the seeded colour rows.
 *
 * In the seed location rather than db/migration, and that is not a detail. Flyway applies schema before
 * seed, so a re-key placed in db/migration ran against an empty jersey_colours on any freshly built
 * database and quietly updated nothing — the guard at the foot of this file caught exactly that. Here it
 * runs after V100 has inserted the rows.
 *
 * Production takes db/migration only and therefore has no colour rows to re-key: an official deployment
 * enters its colours through the admin screens, artwork URL included, against this same one-row-per-design
 * shape.
 *
 * Until now the colour table held placeholder names — slot 05 was "Orange", slot 08 was "Maroon" — that
 * predated the artwork and did not match it. The official rule is now one object, one identity:
 *
 *     slot_number  =  printed design number  =  /jerseys/jersey-NN.jpeg
 *
 * A draw that lands on 05 therefore announces "Maroon / Burgundy" and shows jersey-05.jpeg, because the
 * name and the artwork path are columns of the same row. There is no second mapping anywhere — not in
 * React, not in a service — so there is no pair of tables that can disagree.
 *
 * Every name and hex below comes from a visual audit of the twenty supplied sheets: each file was opened,
 * the number printed at its bottom-left was read, and the base colour was sampled from the artwork's own
 * pixels rather than described from memory. See docs/reference/README.md.
 *
 * <h2>What `accent_hex` means here</h2>
 *
 * It is the colour drawn *on* the segment — the wheel's slot number and label — so it has to stay legible
 * against `primary_hex`. Where a design has a real accent that also contrasts (16's gold, 17's orange,
 * 20's gold) that accent is used, so the wheel echoes the shirt. Where a design's accent is a pale tint of
 * its own base, the legible tint is used instead. The light designs (09, 10, 15, 19) take near-black.
 *
 * <h2>Front and back</h2>
 *
 * Each supplied file is a single presentation sheet containing *both* the front and the back of the shirt.
 * `front_artwork_url` therefore holds the whole sheet and `back_artwork_url` stays NULL: splitting the
 * image would mean cropping artwork the committee approved as final. The UI shows one sheet, uncropped.
 *
 * Updates only — no rows are inserted or deleted, so allocations already referencing these ids stay valid.
 */

DECLARE @event_id BIGINT = (SELECT id FROM events WHERE event_code = 'RCC-LEGENDS-2026');

/*
 * One statement, twenty rows, joined on slot_number. Written as a VALUES join rather than twenty UPDATEs
 * so the whole re-key is atomic: either the table matches the audit or nothing changed.
 */
UPDATE c
SET c.name = d.name,
    c.primary_hex = d.primary_hex,
    c.secondary_hex = d.secondary_hex,
    c.accent_hex = d.accent_hex,
    c.front_artwork_url = d.artwork_url,
    c.back_artwork_url = NULL,
    c.display_order = d.slot_number,
    c.active = 1,
    c.updated_at = SYSUTCDATETIME()
FROM jersey_colours c
         JOIN (VALUES
    (1,  N'Deep Purple',            N'#100030', N'#060018', N'#7B5BD6', N'/jerseys/jersey-01.jpeg'),
    (2,  N'Royal Blue',             N'#0030A0', N'#00206E', N'#FFFFFF', N'/jerseys/jersey-02.jpeg'),
    (3,  N'Orange',                 N'#E05000', N'#A83B00', N'#FFFFFF', N'/jerseys/jersey-03.jpeg'),
    (4,  N'Forest Green',           N'#003010', N'#00200A', N'#7FD43A', N'/jerseys/jersey-04.jpeg'),
    (5,  N'Maroon / Burgundy',      N'#400010', N'#26000A', N'#E8447F', N'/jerseys/jersey-05.jpeg'),
    (6,  N'Purple',                 N'#201060', N'#140A40', N'#9B87E8', N'/jerseys/jersey-06.jpeg'),
    (7,  N'Royal Blue / Gold',      N'#0060B0', N'#00447E', N'#E8C24A', N'/jerseys/jersey-07.jpeg'),
    (8,  N'Navy Blue',              N'#001030', N'#000A20', N'#6E90D6', N'/jerseys/jersey-08.jpeg'),
    (9,  N'Mustard Gold',           N'#D09000', N'#9A6A00', N'#15181D', N'/jerseys/jersey-09.jpeg'),
    (10, N'Lime Green',             N'#B0C010', N'#7E8A0B', N'#15181D', N'/jerseys/jersey-10.jpeg'),
    (11, N'Magenta',                N'#A00040', N'#70002C', N'#FF6FA8', N'/jerseys/jersey-11.jpeg'),
    (12, N'Bright Purple',          N'#401070', N'#2A0A4C', N'#B79BF0', N'/jerseys/jersey-12.jpeg'),
    (13, N'Teal',                   N'#005060', N'#003842', N'#6FD0E0', N'/jerseys/jersey-13.jpeg'),
    (14, N'Dark Teal',              N'#002030', N'#001420', N'#3FA8C0', N'/jerseys/jersey-14.jpeg'),
    (15, N'Yellow / Mustard',       N'#E0A000', N'#A87700', N'#15181D', N'/jerseys/jersey-15.jpeg'),
    (16, N'Dark Green / Gold',      N'#003020', N'#002016', N'#C9A227', N'/jerseys/jersey-16.jpeg'),
    (17, N'Navy Blue / Orange',     N'#001030', N'#000A20', N'#E8722C', N'/jerseys/jersey-17.jpeg'),
    (18, N'Deep Purple / Gold',     N'#201040', N'#14082A', N'#D8A93A', N'/jerseys/jersey-18.jpeg'),
    (19, N'Mint Turquoise',         N'#60B0B0', N'#438080', N'#15181D', N'/jerseys/jersey-19.jpeg'),
    (20, N'Black / Gold',           N'#141419', N'#000000', N'#E0A030', N'/jerseys/jersey-20.jpeg')
) AS d (slot_number, name, primary_hex, secondary_hex, accent_hex, artwork_url)
              ON d.slot_number = c.slot_number
WHERE c.event_id = @event_id;
GO

/*
 * The re-key is only meaningful if it actually landed on twenty rows carrying twenty distinct artwork
 * paths. Checked here, in the migration, so a partial apply fails the deployment rather than leaving the
 * ceremony with a colour whose artwork is missing or shared with another design.
 */
DECLARE @event_id BIGINT = (SELECT id FROM events WHERE event_code = 'RCC-LEGENDS-2026');
DECLARE @with_artwork INT = (
    SELECT COUNT(*) FROM jersey_colours
    WHERE event_id = @event_id AND front_artwork_url LIKE '/jerseys/jersey-%.jpeg');
DECLARE @distinct_artwork INT = (
    SELECT COUNT(DISTINCT front_artwork_url) FROM jersey_colours
    WHERE event_id = @event_id AND front_artwork_url IS NOT NULL);

IF @with_artwork <> 20 OR @distinct_artwork <> 20
    BEGIN
        THROW 50010, 'Jersey colour re-key failed: expected 20 colours each with a distinct /jerseys/jersey-NN.jpeg artwork URL.', 1;
    END
GO
