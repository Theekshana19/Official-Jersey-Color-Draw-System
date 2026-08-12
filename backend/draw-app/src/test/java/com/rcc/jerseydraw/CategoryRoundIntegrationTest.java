package com.rcc.jerseydraw;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rcc.jerseydraw.support.ApiClient;
import com.rcc.jerseydraw.support.IntegrationTest;
import com.rcc.jerseydraw.support.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The two-round ceremony, over HTTP, against real SQL Server.
 *
 * Covers the behaviour the schema alone cannot show: that a Senior lock touches only Senior batches, that
 * Junior is refused until Senior finishes, that Junior is then offered every colour again including the ones
 * Seniors already hold, that membership freezes per round rather than per event, and that the two rounds
 * publish independent commitments which each verify on their own.
 *
 * The colour-uniqueness rules themselves are proven at the database level in {@link CategoryRoundSchemaTest}.
 */
@IntegrationTest
@Import({ApiClient.class, TestDatabase.class})
class CategoryRoundIntegrationTest {

    private static final String SENIOR = "RCC-2026-001-S";
    private static final String JUNIOR = "RCC-2026-001-J";

    @Autowired
    private ApiClient api;

    @Autowired
    private TestDatabase database;

    @Autowired
    private ObjectMapper objectMapper;

    @BeforeEach
    void reset() {
        database.resetToSeed();
    }

    // --- helpers ---

    private List<Long> batchIdsOf(String category) {
        return database.jdbc().queryForList(
                "SELECT id FROM batches WHERE draw_category = ? ORDER BY batch_year", Long.class, category);
    }

    private List<Long> allocatedColourIds(String drawCode) {
        return database.allocatedColourIds(drawCode);
    }

    private JsonNode overview() {
        return api.getAdminJson("/api/admin/events/overview");
    }

    private JsonNode round(String category) {
        for (JsonNode candidate : overview().path("rounds")) {
            if (category.equals(candidate.path("category").asText())) {
                return candidate;
            }
        }
        throw new AssertionError("No " + category + " round in the overview");
    }

    /** Runs a whole round: lock, open, reveal every batch on their behalf, complete. */
    private void runRound(String drawCode) {
        assertThat(api.lock(drawCode).status()).as("lock %s", drawCode).isEqualTo(200);
        assertThat(api.openCeremony(drawCode).status()).isEqualTo(200);
        for (Long batchId : database.jdbc().queryForList(
                "SELECT batch_id FROM draw_allocations WHERE draw_id = ?", Long.class,
                database.drawId(drawCode))) {
            assertThat(api.revealOnBehalf(drawCode, batchId).status()).isEqualTo(200);
        }
        assertThat(api.completeDraw(drawCode).status()).isEqualTo(200);
    }

    // ------------------------------------------------------------------ senior

    @Nested
    @DisplayName("Senior round")
    class Senior {

        @Test
        @DisplayName("Locks over Senior batches only, and allocates no Junior batch")
        void seniorLockTouchesOnlySeniorBatches() {
            List<Long> seniorBatches = batchIdsOf("SENIOR");
            List<Long> juniorBatches = batchIdsOf("JUNIOR");
            assertThat(seniorBatches).isNotEmpty();
            assertThat(juniorBatches).isNotEmpty();

            assertThat(api.lock(SENIOR).status()).isEqualTo(200);

            List<Long> allocatedBatches = database.jdbc().queryForList(
                    "SELECT batch_id FROM draw_allocations WHERE draw_id = ? ORDER BY batch_id",
                    Long.class, database.drawId(SENIOR));

            assertThat(allocatedBatches).containsExactlyInAnyOrderElementsOf(seniorBatches);
            assertThat(allocatedBatches).doesNotContainAnyElementsOf(juniorBatches);
            // And nothing was written for the Junior round at all.
            assertThat(database.countAllocations(JUNIOR)).isZero();
        }

        @Test
        @DisplayName("Every Senior gets exactly one colour, all distinct, from the full pool of twenty")
        void seniorAllocationIsABijection() {
            api.lock(SENIOR);

            List<Long> seniorBatches = batchIdsOf("SENIOR");
            List<Long> colours = allocatedColourIds(SENIOR);

            assertThat(colours).hasSize(seniorBatches.size()).doesNotHaveDuplicates();
            // The candidate pool was every active colour, not a subset: the round reports the surplus.
            JsonNode locked = api.adminOverview(SENIOR);
            assertThat(locked.path("counts").path("activeColours").asInt()).isEqualTo(20);
            assertThat(locked.path("counts").path("allocated").asInt()).isEqualTo(seniorBatches.size());
        }

        @Test
        @DisplayName("Attendance changes nothing about who is allocated")
        void attendanceDoesNotAffectSeniorAllocation() {
            int seniorCount = batchIdsOf("SENIOR").size();
            // Mark every Senior absent before locking.
            database.jdbc().update("""
                    UPDATE p SET p.attendance_status = 'ABSENT'
                    FROM draw_participants p JOIN draws d ON d.id = p.draw_id
                    WHERE d.draw_code = ?
                    """, SENIOR);

            api.lock(SENIOR);

            assertThat(database.countAllocations(SENIOR)).isEqualTo(seniorCount);
        }
    }

    // ------------------------------------------------------------------ ordering

    @Nested
    @DisplayName("Ceremony order")
    class Order {

        @Test
        @DisplayName("Junior cannot be locked while Senior is still in DRAFT")
        void juniorRefusedBeforeSeniorStarts() {
            ApiClient.Response refused = api.lock(JUNIOR);

            assertThat(refused.status()).isEqualTo(409);
            assertThat(refused.json(objectMapper).path("code").asText())
                    .isEqualTo("PREVIOUS_ROUND_NOT_COMPLETE");
            assertThat(database.countAllocations(JUNIOR)).isZero();
        }

        @Test
        @DisplayName("Junior cannot be locked while Senior is LIVE — a direct API call is refused too")
        void juniorRefusedWhileSeniorIsLive() {
            api.lock(SENIOR);
            api.openCeremony(SENIOR);

            ApiClient.Response refused = api.lock(JUNIOR);

            // The browser disabling a button is not enforcement; this is.
            assertThat(refused.status()).isEqualTo(409);
            assertThat(refused.json(objectMapper).path("code").asText())
                    .isEqualTo("PREVIOUS_ROUND_NOT_COMPLETE");
            assertThat(database.countAllocations(JUNIOR)).isZero();
        }

        @Test
        @DisplayName("Junior locks once Senior is COMPLETED")
        void juniorAcceptedAfterSeniorCompletes() {
            runRound(SENIOR);

            assertThat(database.drawStatus(SENIOR)).isEqualTo("COMPLETED");
            assertThat(api.lock(JUNIOR).status()).isEqualTo(200);
            assertThat(database.countAllocations(JUNIOR)).isEqualTo(batchIdsOf("JUNIOR").size());
        }

        @Test
        @DisplayName("Senior being live does not block itself, and the event status tracks the ceremony")
        void eventStatusFollowsTheRounds() {
            assertThat(overview().path("eventStatus").asText()).isEqualTo("SETUP");

            api.lock(SENIOR);
            assertThat(overview().path("eventStatus").asText()).isEqualTo("SENIOR_LOCKED");

            api.openCeremony(SENIOR);
            assertThat(overview().path("eventStatus").asText()).isEqualTo("SENIOR_LIVE");
            assertThat(round("JUNIOR").path("waitingFor").asText()).isEqualTo("SENIOR");
            assertThat(round("JUNIOR").path("canLock").asBoolean()).isFalse();

            for (Long batchId : database.jdbc().queryForList(
                    "SELECT batch_id FROM draw_allocations WHERE draw_id = ?", Long.class,
                    database.drawId(SENIOR))) {
                api.revealOnBehalf(SENIOR, batchId);
            }
            api.completeDraw(SENIOR);

            assertThat(overview().path("eventStatus").asText()).isEqualTo("SENIOR_COMPLETED");
            assertThat(round("JUNIOR").path("canLock").asBoolean()).isTrue();
            assertThat(round("JUNIOR").path("waitingFor").isNull()).isTrue();

            runRound(JUNIOR);
            assertThat(overview().path("eventStatus").asText()).isEqualTo("COMPLETED");
        }
    }

    // ------------------------------------------------------------------ junior pool reset

    @Nested
    @DisplayName("Junior round")
    class Junior {

        @Test
        @DisplayName("Junior is offered all twenty colours again, including those Seniors hold")
        void juniorPoolResets() {
            runRound(SENIOR);
            List<Long> seniorColours = allocatedColourIds(SENIOR);
            assertThat(seniorColours).isNotEmpty();

            api.lock(JUNIOR);
            List<Long> juniorColours = allocatedColourIds(JUNIOR);

            assertThat(juniorColours).hasSize(batchIdsOf("JUNIOR").size()).doesNotHaveDuplicates();
            assertThat(api.adminOverview(JUNIOR).path("counts").path("activeColours").asInt()).isEqualTo(20);

            // The candidate pool included Senior's colours: with 11 Juniors drawing from all 20, at least one
            // overlap is arithmetically forced once 9 colours are already held by Seniors.
            assertThat(juniorColours).as("Junior must be able to receive a colour a Senior already has")
                    .containsAnyElementsOf(seniorColours);
        }

        @Test
        @DisplayName("A Senior and a Junior holding the same colour is persisted, not rejected")
        void crossCategoryDuplicationIsAllowed() {
            runRound(SENIOR);
            api.lock(JUNIOR);

            List<Long> shared = database.jdbc().queryForList("""
                    SELECT s.colour_id
                    FROM draw_allocations s
                             JOIN draws ds ON ds.id = s.draw_id AND ds.draw_code = ?
                             JOIN draw_allocations j ON j.colour_id = s.colour_id
                             JOIN draws dj ON dj.id = j.draw_id AND dj.draw_code = ?
                    """, Long.class, SENIOR, JUNIOR);

            assertThat(shared).as("at least one colour is held in both rounds").isNotEmpty();
        }

        @Test
        @DisplayName("Junior's own colours are unique within Junior")
        void juniorColoursAreUniqueWithinJunior() {
            runRound(SENIOR);
            api.lock(JUNIOR);

            assertThat(allocatedColourIds(JUNIOR)).doesNotHaveDuplicates();
        }
    }

    // ------------------------------------------------------------------ the category freeze

    @Nested
    @DisplayName("Category membership")
    class Membership {

        private ApiClient.Response setCategory(int batchYear, String category) {
            return api.putAdmin("/api/admin/batches/" + database.batchIdForYear(batchYear) + "/category",
                    "{\"drawCategory\":\"" + category + "\"}");
        }

        @Test
        @DisplayName("A batch can be moved between categories before either round locks")
        void editableBeforeLock() {
            assertThat(setCategory(2007, "JUNIOR").status()).isEqualTo(200);

            assertThat(database.jdbc().queryForObject(
                    "SELECT draw_category FROM batches WHERE batch_year = 2007", String.class))
                    .isEqualTo("JUNIOR");
            // And the round it joined now counts it.
            assertThat(round("JUNIOR").path("counts").path("eligible").asInt())
                    .isEqualTo(batchIdsOf("JUNIOR").size());
        }

        @Test
        @DisplayName("Moving a batch out of a locked Senior round is refused")
        void frozenAfterSeniorLocks() {
            api.lock(SENIOR);

            ApiClient.Response refused = setCategory(1995, "JUNIOR");

            assertThat(refused.status()).isEqualTo(409);
            assertThat(refused.json(objectMapper).path("code").asText()).isEqualTo("CATEGORY_LOCKED");
            assertThat(database.jdbc().queryForObject(
                    "SELECT draw_category FROM batches WHERE batch_year = 1995", String.class))
                    .isEqualTo("SENIOR");
        }

        @Test
        @DisplayName("Moving a batch into a locked Senior round is refused")
        void cannotJoinALockedRound() {
            api.lock(SENIOR);

            ApiClient.Response refused = setCategory(2016, "SENIOR");

            assertThat(refused.status()).isEqualTo(409);
            assertThat(refused.json(objectMapper).path("code").asText()).isEqualTo("CATEGORY_LOCKED");
        }

        @Test
        @DisplayName("Junior membership stays editable while Senior is locked, and freezes when Junior locks")
        void juniorEditableUntilJuniorLocks() {
            runRound(SENIOR);

            // Senior is finished; a Junior batch can still be withdrawn from the Junior round.
            assertThat(round("JUNIOR").path("membershipFrozen").asBoolean()).isFalse();
            assertThat(api.setEligibility(JUNIOR, database.batchIdForYear(2025), "WITHDRAWN").status())
                    .isEqualTo(200);

            api.lock(JUNIOR);

            assertThat(round("JUNIOR").path("membershipFrozen").asBoolean()).isTrue();
            ApiClient.Response refused = setCategory(2016, "SENIOR");
            assertThat(refused.status()).isEqualTo(409);
        }

        @Test
        @DisplayName("The year-range action is convenience only — the stored category is what counts")
        void bulkRangeAppliesToStoredCategories() {
            ApiClient.Response response = api.postAdmin("/api/admin/batches/categories",
                    "{\"fromYear\":1992,\"toYear\":2008,\"drawCategory\":\"JUNIOR\"}");
            assertThat(response.status()).isEqualTo(200);

            // Every 1992-2008 batch is now Junior, which no year rule in the backend would ever produce.
            assertThat(database.jdbc().queryForObject(
                    "SELECT COUNT(*) FROM batches WHERE batch_year <= 2008 AND draw_category = 'SENIOR'",
                    Integer.class)).isZero();
            assertThat(round("SENIOR").path("counts").path("eligible").asInt()).isZero();

            // And it is reversible, because it is only data.
            assertThat(api.postAdmin("/api/admin/batches/categories",
                    "{\"fromYear\":1992,\"toYear\":2008,\"drawCategory\":\"SENIOR\"}").status())
                    .isEqualTo(200);
            assertThat(round("SENIOR").path("counts").path("eligible").asInt()).isPositive();
        }

        @Test
        @DisplayName("A bulk range touching a locked round changes nothing at all")
        void bulkRangeIsAllOrNothing() {
            api.lock(SENIOR);
            String before = database.jdbc().queryForObject(
                    "SELECT draw_category FROM batches WHERE batch_year = 2016", String.class);

            ApiClient.Response refused = api.postAdmin("/api/admin/batches/categories",
                    "{\"fromYear\":1992,\"toYear\":2025,\"drawCategory\":\"JUNIOR\"}");

            assertThat(refused.status()).isEqualTo(409);
            // The Junior batch in range was not quietly rewritten before the Senior one failed.
            assertThat(database.jdbc().queryForObject(
                    "SELECT draw_category FROM batches WHERE batch_year = 2016", String.class))
                    .isEqualTo(before);
        }
    }

    // ------------------------------------------------------------------ commitments and redaction

    @Nested
    @DisplayName("Commitments and secrecy")
    class Commitments {

        @Test
        @DisplayName("Each round has its own commitment, nonce and verification package")
        void roundsCommitIndependently() {
            runRound(SENIOR);
            runRound(JUNIOR);

            String seniorHash = database.commitmentHash(SENIOR);
            String juniorHash = database.commitmentHash(JUNIOR);
            assertThat(seniorHash).matches("[0-9a-f]{64}");
            assertThat(juniorHash).matches("[0-9a-f]{64}");
            assertThat(seniorHash).isNotEqualTo(juniorHash);

            String seniorNonce = database.jdbc().queryForObject(
                    "SELECT commitment_nonce FROM draws WHERE draw_code = ?", String.class, SENIOR);
            String juniorNonce = database.jdbc().queryForObject(
                    "SELECT commitment_nonce FROM draws WHERE draw_code = ?", String.class, JUNIOR);
            assertThat(seniorNonce).isNotEqualTo(juniorNonce);

            // Each verifies on its own, and each canonical document names its own round.
            JsonNode seniorPackage = api.publicVerification(SENIOR).json(objectMapper);
            JsonNode juniorPackage = api.publicVerification(JUNIOR).json(objectMapper);

            assertThat(seniorPackage.path("verified").asBoolean()).isTrue();
            assertThat(juniorPackage.path("verified").asBoolean()).isTrue();
            assertThat(seniorPackage.path("canonicalForm").asText()).contains("drawId=" + SENIOR);
            assertThat(juniorPackage.path("canonicalForm").asText()).contains("drawId=" + JUNIOR);
            assertThat(seniorPackage.path("commitmentHash").asText()).isEqualTo(seniorHash);
            assertThat(juniorPackage.path("commitmentHash").asText()).isEqualTo(juniorHash);
        }

        @Test
        @DisplayName("The event overview never carries a colour, before or after either lock")
        void overviewNeverLeaksSealedResults() {
            String before = overview().toString();
            assertThat(before).doesNotContain("colourId", "primaryHex", "colourNumber");

            api.lock(SENIOR);
            api.openCeremony(SENIOR);

            String after = overview().toString();
            assertThat(after).doesNotContain("colourId", "primaryHex", "colourNumber");
            for (String colourName : List.of("Royal Blue", "Turquoise", "Burgundy", "Silver")) {
                assertThat(after).doesNotContain("\"" + colourName + "\"");
            }
            // The commitment is published on purpose; the nonce that would invert it is not.
            assertThat(round("SENIOR").path("commitmentHash").asText()).matches("[0-9a-f]{64}");
            assertThat(after).doesNotContain(database.jdbc().queryForObject(
                    "SELECT commitment_nonce FROM draws WHERE draw_code = ?", String.class, SENIOR));
        }
    }
}
