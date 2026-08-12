package com.rcc.jerseydraw;

import com.rcc.jerseydraw.audit.AuditService;
import com.rcc.jerseydraw.draw.application.DrawLockService;
import com.rcc.jerseydraw.shared.ApiException;
import com.rcc.jerseydraw.support.IntegrationTest;
import com.rcc.jerseydraw.support.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The lock transaction: the one operation whose correctness the whole tournament rests on.
 */
@IntegrationTest
class DrawLockIntegrationTest {

    private static final String DRAW = "RCC-2026-001";

    @Autowired
    private DrawLockService lockService;

    @Autowired
    private TestDatabase database;

    @BeforeEach
    void reset() {
        database.resetToSeed();
    }

    @Test
    @DisplayName("20 eligible batches and 20 colours produce 20 unique allocations")
    void twentyByTwenty() {
        DrawLockService.LockOutcome outcome = lockService.lockOfficialDraw(DRAW, "admin");

        assertThat(outcome.allocatedCount()).isEqualTo(20);
        assertThat(outcome.unusedColourCount()).isZero();
        assertThat(outcome.commitmentHash()).matches("[0-9a-f]{64}");
        assertThat(outcome.algorithmVersion()).isEqualTo("RCC_SECURE_SHUFFLE_V1");
        assertThat(outcome.alreadyLocked()).isFalse();

        assertThat(database.countAllocations(DRAW)).isEqualTo(20);
        assertThat(database.allocatedColourIds(DRAW)).doesNotHaveDuplicates().hasSize(20);
        assertThat(database.drawStatus(DRAW)).isEqualTo("LOCKED");
    }

    @Test
    @DisplayName("19 eligible batches and 20 colours produce 19 allocations and exactly one unused colour")
    void nineteenByTwenty() {
        database.setEligibility(1995, "WITHDRAWN");

        DrawLockService.LockOutcome outcome = lockService.lockOfficialDraw(DRAW, "admin");

        assertThat(outcome.allocatedCount()).isEqualTo(19);
        assertThat(outcome.unusedColourCount()).isEqualTo(1);
        assertThat(database.countAllocations(DRAW)).isEqualTo(19);
        assertThat(database.allocatedColourIds(DRAW)).doesNotHaveDuplicates().hasSize(19);

        // The withdrawn batch has no allocation, and is recorded as considered and excluded.
        assertThat(database.allocatedColourFor(DRAW, database.batchIdForYear(1995))).isNull();
        assertThat(includedInAllocation(1995)).isFalse();
        assertThat(includedInAllocation(2016)).isTrue();
    }

    @Test
    @DisplayName("17 ready, 2 not ready and 1 absent — all 20 are still allocated")
    void attendanceDoesNotAffectAllocation() {
        // This is the seeded split; asserted here so the test states the premise it is checking.
        assertThat(attendanceCount("READY")).isEqualTo(17);
        assertThat(attendanceCount("NOT_READY")).isEqualTo(2);
        assertThat(attendanceCount("ABSENT")).isEqualTo(1);

        lockService.lockOfficialDraw(DRAW, "admin");

        assertThat(database.countAllocations(DRAW)).isEqualTo(20);
        for (int year : List.of(1998, 2022, 2017)) {
            assertThat(database.allocatedColourFor(DRAW, database.batchIdForYear(year)))
                    .as("batch %d is not ready or absent but must still be allocated", year)
                    .isNotNull();
        }
    }

    @Test
    @DisplayName("Every eligible batch gets exactly one colour and no colour is shared")
    void allocationIsABijection() {
        lockService.lockOfficialDraw(DRAW, "admin");

        List<Long> colourIds = database.allocatedColourIds(DRAW);
        List<Long> batchIds = database.jdbc().queryForList("""
                SELECT a.batch_id FROM draw_allocations a
                JOIN draws d ON d.id = a.draw_id WHERE d.draw_code = ?
                """, Long.class, DRAW);

        assertThat(Set.copyOf(colourIds)).hasSize(20);
        assertThat(Set.copyOf(batchIds)).hasSize(20);

        List<Long> eligible = database.jdbc().queryForList(
                "SELECT id FROM batches WHERE eligibility_status = 'ELIGIBLE'", Long.class);
        assertThat(batchIds).containsExactlyInAnyOrderElementsOf(eligible);
    }

    @Test
    @DisplayName("A repeated lock returns the original result and does not re-shuffle")
    void lockIsIdempotent() {
        DrawLockService.LockOutcome first = lockService.lockOfficialDraw(DRAW, "admin");
        List<Long> firstColours = database.allocatedColourIds(DRAW);

        DrawLockService.LockOutcome retry = lockService.lockOfficialDraw(DRAW, "admin");

        assertThat(retry.alreadyLocked()).isTrue();
        assertThat(retry.commitmentHash()).isEqualTo(first.commitmentHash());
        assertThat(retry.lockedAt()).isEqualTo(first.lockedAt());
        assertThat(database.countAllocations(DRAW)).isEqualTo(20);
        assertThat(database.allocatedColourIds(DRAW)).isEqualTo(firstColours);
    }

    @Test
    @DisplayName("Two simultaneous locks produce one allocation set, not two")
    void concurrentLocksDoNotDoubleAllocate() throws Exception {
        int threads = 4;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);

        List<Callable<Object>> attempts = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            attempts.add(() -> {
                start.await(5, TimeUnit.SECONDS);
                try {
                    return lockService.lockOfficialDraw(DRAW, "admin");
                } catch (RuntimeException failure) {
                    return failure;
                }
            });
        }

        List<Future<Object>> futures = new ArrayList<>();
        for (Callable<Object> attempt : attempts) {
            futures.add(pool.submit(attempt));
        }
        start.countDown();

        List<DrawLockService.LockOutcome> outcomes = new ArrayList<>();
        for (Future<Object> future : futures) {
            Object result = future.get(60, TimeUnit.SECONDS);
            if (result instanceof DrawLockService.LockOutcome outcome) {
                outcomes.add(outcome);
            }
        }
        pool.shutdownNow();

        // Whatever happened at the edges, the database must hold exactly one draw's worth of
        // allocations, and every successful caller must have been told the same hash.
        assertThat(database.countAllocations(DRAW)).isEqualTo(20);
        assertThat(database.allocatedColourIds(DRAW)).doesNotHaveDuplicates().hasSize(20);
        assertThat(outcomes).isNotEmpty();
        assertThat(outcomes.stream().map(DrawLockService.LockOutcome::commitmentHash).distinct())
                .hasSize(1);
        assertThat(outcomes.stream().filter(outcome -> !outcome.alreadyLocked()).count())
                .as("exactly one caller performed the allocation")
                .isEqualTo(1);
    }

    @Test
    @DisplayName("Fewer colours than batches is refused, and nothing is written")
    void tooFewColoursRollsBack() {
        for (int slot = 1; slot <= 5; slot++) {
            database.setColourActive(slot, false);
        }

        assertThatThrownBy(() -> lockService.lockOfficialDraw(DRAW, "admin"))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("only 15 active colours");

        assertThat(database.countAllocations(DRAW)).isZero();
        assertThat(database.drawStatus(DRAW)).isEqualTo("DRAFT");
        assertThat(database.commitmentHash(DRAW)).isNull();
    }

    @Test
    @DisplayName("A draw with no eligible batches is refused")
    void noEligibleBatchesRollsBack() {
        database.jdbc().update("UPDATE batches SET eligibility_status = 'WITHDRAWN'");

        assertThatThrownBy(() -> lockService.lockOfficialDraw(DRAW, "admin"))
                .isInstanceOf(ApiException.class);

        assertThat(database.countAllocations(DRAW)).isZero();
        assertThat(database.drawStatus(DRAW)).isEqualTo("DRAFT");
    }

    @Test
    @DisplayName("A failed lock leaves no partial allocation behind")
    void failedLockIsAllOrNothing() {
        // Deactivating colours mid-flight is not possible from outside a transaction, so the failure is
        // triggered the same way it would happen in reality — an input that cannot produce a valid draw —
        // and the assertion is that nothing at all was written, not merely that the status is unchanged.
        database.setColourActive(1, false);
        database.setEligibility(1995, "ELIGIBLE");

        assertThatThrownBy(() -> lockService.lockOfficialDraw(DRAW, "admin"))
                .isInstanceOf(ApiException.class);

        assertThat(database.countAllocations(DRAW)).isZero();
        assertThat(database.jdbc().queryForObject(
                "SELECT COUNT(*) FROM draw_participants WHERE included_in_allocation = 1", Integer.class))
                .isZero();
        assertThat(database.auditCount(AuditService.DRAW_LOCKED)).isZero();
        assertThat(database.auditCount(AuditService.ALLOCATIONS_GENERATED)).isZero();
    }

    @Test
    @DisplayName("Locking writes audit records that never name a colour")
    void auditRecordsCountsNotColours() {
        lockService.lockOfficialDraw(DRAW, "admin");

        assertThat(database.auditCount(AuditService.DRAW_LOCKED)).isEqualTo(1);
        assertThat(database.auditCount(AuditService.ALLOCATIONS_GENERATED)).isEqualTo(1);
        assertThat(database.auditCount(AuditService.COMMITMENT_PUBLISHED)).isEqualTo(1);

        String payloads = database.auditPayloads();
        assertThat(payloads).contains("eligibleBatches", "commitmentHash");
        assertThat(payloads).doesNotContain("colourId", "colour_id");
        for (String colourName : List.of("Purple", "Lime Green", "Turquoise", "Burgundy")) {
            assertThat(payloads)
                    .as("the audit log must not reveal an unrevealed colour")
                    .doesNotContain(colourName);
        }
    }

    @Test
    @DisplayName("The frozen participant snapshot records the list the draw actually ran against")
    void participantSnapshotIsFrozen() {
        lockService.lockOfficialDraw(DRAW, "admin");

        assertThat(database.jdbc().queryForObject("""
                SELECT COUNT(*) FROM draw_participants p
                JOIN draws d ON d.id = p.draw_id
                WHERE d.draw_code = ?
                  AND p.snapshot_display_name IS NOT NULL AND p.snapshot_eligibility IS NOT NULL
                """, Integer.class, DRAW)).isEqualTo(20);

        String snapshot = database.jdbc().queryForObject("""
                SELECT p.snapshot_display_name FROM draw_participants p
                JOIN batches b ON b.id = p.batch_id
                JOIN draws d ON d.id = p.draw_id
                WHERE d.draw_code = ? AND b.batch_year = 2016
                """, String.class, DRAW);
        assertThat(snapshot).isEqualTo("2016 A/L");
    }

    private boolean includedInAllocation(int batchYear) {
        return Boolean.TRUE.equals(database.jdbc().queryForObject("""
                SELECT p.included_in_allocation FROM draw_participants p
                JOIN batches b ON b.id = p.batch_id
                JOIN draws d ON d.id = p.draw_id
                WHERE d.draw_code = ? AND b.batch_year = ?
                """, Boolean.class, DRAW, batchYear));
    }

    private int attendanceCount(String status) {
        return database.jdbc().queryForObject("""
                SELECT COUNT(*) FROM draw_participants p
                JOIN draws d ON d.id = p.draw_id
                WHERE d.draw_code = ? AND p.attendance_status = ?
                """, Integer.class, DRAW, status);
    }
}
