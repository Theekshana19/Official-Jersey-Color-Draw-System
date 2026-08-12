package com.rcc.jerseydraw;

import com.rcc.jerseydraw.support.IntegrationTest;
import com.rcc.jerseydraw.support.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Proves the schema is what the migrations say it is, and that the integrity rules in V9 are real rather
 * than documentation.
 *
 * The context starting at all already proves a lot: Flyway applies all ten migrations and Hibernate runs
 * with {@code ddl-auto=validate}, so an entity that disagreed with a column would fail before any test
 * ran.
 */
@IntegrationTest
class SchemaAndMigrationTest {

    @Autowired
    private TestDatabase database;

    @BeforeEach
    void reset() {
        database.resetToSeed();
    }

    @Test
    @DisplayName("Every migration applied and the seed produced the expected starting state")
    void migrationsAndSeedApplied() {
        // Eleven schema migrations plus the three development seeds. Counting rather than naming them is
        // deliberate: a migration that was written but never picked up is the failure this is here to catch.
        assertThat(database.jdbc().queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history WHERE success = 1", Integer.class))
                .isEqualTo(14);

        assertThat(database.jdbc().queryForObject("SELECT COUNT(*) FROM batches", Integer.class))
                .isEqualTo(20);
        assertThat(database.jdbc().queryForObject("SELECT COUNT(*) FROM jersey_colours", Integer.class))
                .isEqualTo(20);
        // Per draw, not per table: the seed holds the undivided draw plus a Senior and a Junior round.
        assertThat(database.jdbc().queryForObject("""
                SELECT COUNT(*)
                FROM draw_participants p
                         JOIN draws d ON d.id = p.draw_id
                WHERE d.draw_code = 'RCC-2026-001'
                """, Integer.class)).isEqualTo(20);
        assertThat(database.drawStatus("RCC-2026-001")).isEqualTo("DRAFT");
        assertThat(database.countAllocations("RCC-2026-001")).isZero();
    }

    @Test
    @DisplayName("Seeded attendance is 17 ready, 2 not ready, 1 absent — all 20 still eligible")
    void seededAttendanceSplit() {
        assertThat(attendance("RCC-2026-001", "READY")).isEqualTo(17);
        assertThat(attendance("RCC-2026-001", "NOT_READY")).isEqualTo(2);
        assertThat(attendance("RCC-2026-001", "ABSENT")).isEqualTo(1);

        // The category rounds mirror the same split across their own participants, and between them cover
        // every batch exactly once.
        assertThat(attendance("RCC-2026-001-S", "READY") + attendance("RCC-2026-001-J", "READY"))
                .isEqualTo(17);
        assertThat(database.jdbc().queryForObject("""
                SELECT COUNT(*)
                FROM draw_participants p
                         JOIN draws d ON d.id = p.draw_id
                WHERE d.category IS NOT NULL
                """, Integer.class)).isEqualTo(20);

        assertThat(database.jdbc().queryForObject(
                "SELECT COUNT(*) FROM batches WHERE eligibility_status = 'ELIGIBLE'", Integer.class))
                .isEqualTo(20);
    }

    @Test
    @DisplayName("The V9 integrity objects all exist")
    void integrityObjectsExist() {
        assertThat(database.objectExists("uq_draw_allocations_draw_batch")).isTrue();
        assertThat(database.objectExists("uq_draw_allocations_draw_colour")).isTrue();
        assertThat(database.objectExists("tr_draw_allocations_immutable")).isTrue();
        assertThat(database.objectExists("tr_audit_events_append_only")).isTrue();
        assertThat(database.objectExists("ck_draws_commitment_present")).isTrue();
        assertThat(database.objectExists("ck_draws_cancellation_reason")).isTrue();
        assertThat(database.objectExists("ck_batches_eligibility")).isTrue();
        assertThat(database.objectExists("ck_draw_participants_reveal_pairing")).isTrue();
    }

    @Test
    @DisplayName("A batch cannot be given two colours in the same draw")
    void duplicateBatchAllocationRejected() {
        Long drawId = database.drawId("RCC-2026-001");
        Long batchId = database.batchIdForYear(2016);

        insertAllocation(drawId, batchId, colourId(1));

        assertThatThrownBy(() -> insertAllocation(drawId, batchId, colourId(2)))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    @DisplayName("A colour cannot be given to two batches in the same draw")
    void duplicateColourAllocationRejected() {
        Long drawId = database.drawId("RCC-2026-001");

        insertAllocation(drawId, database.batchIdForYear(2016), colourId(7));

        assertThatThrownBy(() -> insertAllocation(drawId, database.batchIdForYear(2015), colourId(7)))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    @DisplayName("The same colour may be reused by a different draw")
    void colourUniquenessIsPerDraw() {
        Long firstDraw = database.drawId("RCC-2026-001");
        database.jdbc().update("""
                INSERT INTO draws (event_id, draw_code, status) VALUES (?, 'RCC-2026-002', 'DRAFT')
                """, database.eventId());
        Long secondDraw = database.drawId("RCC-2026-002");

        insertAllocation(firstDraw, database.batchIdForYear(2016), colourId(7));
        insertAllocation(secondDraw, database.batchIdForYear(2016), colourId(7));

        assertThat(database.countAllocations("RCC-2026-001")).isEqualTo(1);
        assertThat(database.countAllocations("RCC-2026-002")).isEqualTo(1);
    }

    @Test
    @DisplayName("An allocation cannot be updated, even directly in SQL")
    void allocationsCannotBeUpdated() {
        Long drawId = database.drawId("RCC-2026-001");
        insertAllocation(drawId, database.batchIdForYear(2016), colourId(7));

        assertThatThrownBy(() -> database.jdbc().update(
                "UPDATE draw_allocations SET colour_id = ? WHERE draw_id = ?", colourId(8), drawId))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("immutable");
    }

    @Test
    @DisplayName("An allocation cannot be deleted, even directly in SQL")
    void allocationsCannotBeDeleted() {
        Long drawId = database.drawId("RCC-2026-001");
        insertAllocation(drawId, database.batchIdForYear(2016), colourId(7));

        assertThatThrownBy(() -> database.jdbc().update(
                "DELETE FROM draw_allocations WHERE draw_id = ?", drawId))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("immutable");
    }

    @Test
    @DisplayName("Audit history is append-only")
    void auditEventsCannotBeRewritten() {
        database.jdbc().update("""
                INSERT INTO audit_events (id, draw_id, event_type, actor_type, payload_json)
                VALUES (NEXT VALUE FOR seq_audit_events, ?, 'TEST', 'SYSTEM', '{}')
                """, database.drawId("RCC-2026-001"));

        assertThatThrownBy(() -> database.jdbc().update(
                "UPDATE audit_events SET event_type = 'TAMPERED' WHERE event_type = 'TEST'"))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> database.jdbc().update(
                "DELETE FROM audit_events WHERE event_type = 'TEST'"))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    @DisplayName("A draw cannot reach LOCKED without a commitment")
    void lockedDrawMustCarryItsCommitment() {
        assertThatThrownBy(() -> database.jdbc().update(
                "UPDATE draws SET status = 'LOCKED' WHERE draw_code = 'RCC-2026-001'"))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    @DisplayName("A cancellation cannot be recorded without a reason")
    void cancellationRequiresAReason() {
        assertThatThrownBy(() -> database.jdbc().update(
                "UPDATE draws SET status = 'CANCELLED' WHERE draw_code = 'RCC-2026-001'"))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    @DisplayName("Attendance values are not accepted as eligibility")
    void attendanceIsNotEligibility() {
        assertThatThrownBy(() -> database.jdbc().update(
                "UPDATE batches SET eligibility_status = 'ABSENT' WHERE batch_year = 2017"))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> database.jdbc().update(
                "UPDATE batches SET eligibility_status = 'READY' WHERE batch_year = 2016"))
                .isInstanceOf(DataAccessException.class);
    }

    /**
     * Attendance within one draw.
     *
     * Scoped to a draw code rather than counting the whole table. The seed now contains three draws — the
     * undivided RCC-2026-001 plus a Senior and a Junior round — so an unscoped count answers a question
     * nobody asked and would keep changing as fixtures are added.
     */
    private int attendance(String drawCode, String status) {
        return database.jdbc().queryForObject("""
                SELECT COUNT(*)
                FROM draw_participants p
                         JOIN draws d ON d.id = p.draw_id
                WHERE d.draw_code = ?
                  AND p.attendance_status = ?
                """, Integer.class, drawCode, status);
    }

    private Long colourId(int slotNumber) {
        return database.jdbc().queryForObject(
                "SELECT id FROM jersey_colours WHERE slot_number = ?", Long.class, slotNumber);
    }

    private void insertAllocation(Long drawId, Long batchId, Long colourId) {
        database.jdbc().update(
                "INSERT INTO draw_allocations (id, draw_id, batch_id, colour_id) VALUES (NEXT VALUE FOR seq_draw_allocations, ?, ?, ?)",
                drawId, batchId, colourId);
    }
}
