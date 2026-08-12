package com.rcc.jerseydraw;

import com.rcc.jerseydraw.support.IntegrationTest;
import com.rcc.jerseydraw.support.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The claim the category model rests on, checked against SQL Server rather than argued about.
 *
 * A category round is a draw, so the unique indexes added in V9 — {@code (draw_id, batch_id)} and
 * {@code (draw_id, colour_id)} — became per-category the moment the category was put on the draw. That is
 * the entire mechanism by which a Senior and a Junior may share colour #05 while two Seniors may not, and
 * it is worth proving at the database level, because it is the reason no allocation query needs a category
 * branch and no data was migrated out from under the immutability trigger.
 *
 * These tests write allocation rows directly. That is deliberate: the point is what the database permits,
 * not what the service layer happens to attempt.
 */
@IntegrationTest
@Import(TestDatabase.class)
class CategoryRoundSchemaTest {

    private static final String SENIOR = "RCC-2026-001-S";
    private static final String JUNIOR = "RCC-2026-001-J";

    @Autowired
    private TestDatabase database;

    @BeforeEach
    void reset() {
        database.resetToSeed();
    }

    private Long drawId(String drawCode) {
        return database.drawId(drawCode);
    }

    private Long batchId(int year) {
        return database.batchIdForYear(year);
    }

    private Long colourId(int slot) {
        return database.jdbc().queryForObject(
                "SELECT id FROM jersey_colours WHERE slot_number = ?", Long.class, slot);
    }

    private void allocate(String drawCode, int batchYear, int colourSlot) {
        database.jdbc().update("""
                INSERT INTO draw_allocations (id, draw_id, batch_id, colour_id)
                VALUES (NEXT VALUE FOR seq_draw_allocations, ?, ?, ?)
                """, drawId(drawCode), batchId(batchYear), colourId(colourSlot));
    }

    // ------------------------------------------------------------------ the seeded rounds

    @Test
    @DisplayName("The event has a Senior round and a Junior round, in ceremony order")
    void bothRoundsExist() {
        List<String> rounds = database.jdbc().queryForList("""
                SELECT category FROM draws
                WHERE category IS NOT NULL
                ORDER BY round_order
                """, String.class);

        assertThat(rounds).containsExactly("SENIOR", "JUNIOR");
        assertThat(database.drawStatus(SENIOR)).isEqualTo("DRAFT");
        assertThat(database.drawStatus(JUNIOR)).isEqualTo("DRAFT");
    }

    @Test
    @DisplayName("Every batch is categorised, and each round's participants are only its own category")
    void categoriesAreSeededAndParticipantsMatch() {
        assertThat(database.jdbc().queryForObject(
                "SELECT COUNT(*) FROM batches WHERE draw_category IS NULL", Integer.class)).isZero();

        // The current committee rule, as data: 1992-2008 Senior, 2009-2025 Junior.
        assertThat(database.jdbc().queryForObject(
                "SELECT COUNT(*) FROM batches WHERE draw_category = 'SENIOR' AND batch_year > 2008",
                Integer.class)).isZero();
        assertThat(database.jdbc().queryForObject(
                "SELECT COUNT(*) FROM batches WHERE draw_category = 'JUNIOR' AND batch_year <= 2008",
                Integer.class)).isZero();

        // A Senior round holding a Junior batch's participant row would let a Junior reveal in round one.
        assertThat(database.jdbc().queryForObject("""
                SELECT COUNT(*)
                FROM draw_participants p
                         JOIN draws d ON d.id = p.draw_id
                         JOIN batches b ON b.id = p.batch_id
                WHERE d.category IS NOT NULL
                  AND b.draw_category <> d.category
                """, Integer.class)).isZero();

        int senior = database.jdbc().queryForObject(
                "SELECT COUNT(*) FROM batches WHERE draw_category = 'SENIOR'", Integer.class);
        int junior = database.jdbc().queryForObject(
                "SELECT COUNT(*) FROM batches WHERE draw_category = 'JUNIOR'", Integer.class);
        assertThat(senior + junior).isEqualTo(20);
    }

    // ------------------------------------------------------------------ the uniqueness boundary

    @Test
    @DisplayName("The same colour may be held once in Senior and once in Junior")
    void sameColourAcrossCategoriesPersists() {
        allocate(SENIOR, 1995, 5);
        allocate(JUNIOR, 2016, 5);

        // Both rows exist: the colour pool genuinely resets between rounds.
        assertThat(database.jdbc().queryForObject(
                "SELECT COUNT(*) FROM draw_allocations WHERE colour_id = ?", Integer.class, colourId(5)))
                .isEqualTo(2);
        assertThat(database.allocatedColourFor(SENIOR, batchId(1995))).isEqualTo(colourId(5));
        assertThat(database.allocatedColourFor(JUNIOR, batchId(2016))).isEqualTo(colourId(5));
    }

    @Test
    @DisplayName("Two Senior batches cannot hold the same colour")
    void duplicateColourWithinSeniorIsRefused() {
        allocate(SENIOR, 1995, 5);

        assertThatThrownBy(() -> allocate(SENIOR, 1998, 5))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("Two Junior batches cannot hold the same colour")
    void duplicateColourWithinJuniorIsRefused() {
        allocate(JUNIOR, 2016, 5);

        assertThatThrownBy(() -> allocate(JUNIOR, 2018, 5))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("A batch cannot be allocated twice within the same round")
    void duplicateBatchWithinARoundIsRefused() {
        allocate(SENIOR, 1995, 5);

        assertThatThrownBy(() -> allocate(SENIOR, 1995, 7))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("A round's allocations stay immutable, exactly as before categories")
    void allocationsRemainImmutable() {
        allocate(SENIOR, 1995, 5);

        assertThatThrownBy(() -> database.jdbc().update(
                "UPDATE draw_allocations SET colour_id = ? WHERE draw_id = ?",
                colourId(6), drawId(SENIOR)))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
    }

    // ------------------------------------------------------------------ one round per category

    @Test
    @DisplayName("An event cannot have two rounds of the same category")
    void secondRoundOfACategoryIsRefused() {
        Long eventId = database.eventId();

        // Two Senior rounds would mean two conflicting Senior commitments for one ceremony.
        assertThatThrownBy(() -> database.jdbc().update("""
                INSERT INTO draws (event_id, draw_code, status, category, round_order)
                VALUES (?, 'RCC-2026-001-S2', 'DRAFT', 'SENIOR', 1)
                """, eventId))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("Uncategorised draws are still allowed, so pre-category draws stay valid")
    void legacyDrawsAreUnaffected() {
        // RCC-2026-001 predates categories and is allocated as one undivided round.
        assertThat(database.jdbc().queryForObject(
                "SELECT COUNT(*) FROM draws WHERE draw_code = 'RCC-2026-001' AND category IS NULL",
                Integer.class)).isEqualTo(1);

        Long eventId = database.eventId();
        database.jdbc().update("""
                INSERT INTO draws (event_id, draw_code, status)
                VALUES (?, 'RCC-2026-009', 'DRAFT')
                """, eventId);

        assertThat(database.drawStatus("RCC-2026-009")).isEqualTo("DRAFT");
    }
}
