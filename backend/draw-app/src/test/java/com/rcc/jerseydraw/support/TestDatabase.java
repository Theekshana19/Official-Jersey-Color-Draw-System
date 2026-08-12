package com.rcc.jerseydraw.support;

import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Resets the test database to the seeded state.
 *
 * Uses Flyway clean-and-migrate rather than deleting rows, for two reasons: it restores the triggers and
 * constraints as well as the data, so a test that deliberately breaks something cannot leak into the
 * next one; and it re-runs the real seed migration, so tests exercise the same starting data the
 * application ships with instead of a hand-rolled fixture that could drift from it.
 */
@Component
public class TestDatabase {

    private final Flyway flyway;
    private final JdbcTemplate jdbcTemplate;

    public TestDatabase(Flyway flyway, JdbcTemplate jdbcTemplate) {
        this.flyway = flyway;
        this.jdbcTemplate = jdbcTemplate;
    }

    public void resetToSeed() {
        flyway.clean();
        flyway.migrate();
    }

    public Long eventId() {
        return jdbcTemplate.queryForObject(
                "SELECT id FROM events WHERE event_code = 'RCC-LEGENDS-2026'", Long.class);
    }

    public Long batchIdForYear(int batchYear) {
        return jdbcTemplate.queryForObject(
                "SELECT id FROM batches WHERE batch_year = ?", Long.class, batchYear);
    }

    public Long drawId(String drawCode) {
        return jdbcTemplate.queryForObject(
                "SELECT id FROM draws WHERE draw_code = ?", Long.class, drawCode);
    }

    public int countAllocations(String drawCode) {
        return jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM draw_allocations a
                JOIN draws d ON d.id = a.draw_id
                WHERE d.draw_code = ?
                """, Integer.class, drawCode);
    }

    public List<Long> allocatedColourIds(String drawCode) {
        return jdbcTemplate.queryForList("""
                SELECT a.colour_id FROM draw_allocations a
                JOIN draws d ON d.id = a.draw_id
                WHERE d.draw_code = ?
                ORDER BY a.batch_id
                """, Long.class, drawCode);
    }

    public Long allocatedColourFor(String drawCode, Long batchId) {
        List<Long> found = jdbcTemplate.queryForList("""
                SELECT a.colour_id FROM draw_allocations a
                JOIN draws d ON d.id = a.draw_id
                WHERE d.draw_code = ? AND a.batch_id = ?
                """, Long.class, drawCode, batchId);
        return found.isEmpty() ? null : found.getFirst();
    }

    public String drawStatus(String drawCode) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM draws WHERE draw_code = ?", String.class, drawCode);
    }

    public String commitmentHash(String drawCode) {
        return jdbcTemplate.queryForObject(
                "SELECT commitment_hash FROM draws WHERE draw_code = ?", String.class, drawCode);
    }

    public void setEligibility(int batchYear, String status) {
        jdbcTemplate.update("UPDATE batches SET eligibility_status = ? WHERE batch_year = ?",
                status, batchYear);
    }

    public void setColourActive(int slotNumber, boolean active) {
        jdbcTemplate.update("UPDATE jersey_colours SET active = ? WHERE slot_number = ?",
                active, slotNumber);
    }

    public void setAttendance(String drawCode, int batchYear, String attendance) {
        jdbcTemplate.update("""
                UPDATE p SET attendance_status = ?
                FROM draw_participants p
                JOIN draws d ON d.id = p.draw_id
                JOIN batches b ON b.id = p.batch_id
                WHERE d.draw_code = ? AND b.batch_year = ?
                """, attendance, drawCode, batchYear);
    }

    public long auditCount(String eventType) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_events WHERE event_type = ?", Long.class, eventType);
    }

    public String auditPayloads() {
        List<String> payloads = jdbcTemplate.queryForList(
                "SELECT payload_json FROM audit_events WHERE payload_json IS NOT NULL", String.class);
        return String.join("\n", payloads);
    }

    /** True if a named constraint, index or trigger exists — used to prove V9 actually applied. */
    public boolean objectExists(String name) {
        Integer count = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM (
                    SELECT name FROM sys.objects
                    UNION ALL SELECT name FROM sys.indexes
                    UNION ALL SELECT name FROM sys.check_constraints
                ) AS all_objects
                WHERE name = ?
                """, Integer.class, name);
        return count != null && count > 0;
    }

    public JdbcTemplate jdbc() {
        return jdbcTemplate;
    }
}
