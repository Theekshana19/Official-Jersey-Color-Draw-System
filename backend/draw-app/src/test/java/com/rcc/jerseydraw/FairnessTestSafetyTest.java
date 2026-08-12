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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * COMMITTEE_TEST_ONLY — delete this file when the fairness test is removed. See
 * {@code com.rcc.jerseydraw.committeetest} package README.
 *
 * The fairness test's whole value depends on two claims, and this file exists to make both of them
 * checkable rather than asserted in a comment:
 *
 * <ol>
 *   <li>It runs the <strong>real</strong> allocation engine — same algorithm version, same one-to-one
 *       guarantee, genuinely random from run to run.</li>
 *   <li>It changes <strong>nothing</strong>. Every ceremony table is compared row by row before and
 *       after repeated runs, including after a real lock, when there are official allocations sitting in
 *       the database that a careless implementation could overwrite or leak.</li>
 * </ol>
 */
@IntegrationTest
@Import({ApiClient.class, TestDatabase.class})
class FairnessTestSafetyTest {

    private static final String DRAW = "RCC-2026-001";

    /**
     * Every table the ceremony's correctness depends on. Ordered so a diff reads sensibly, and complete on
     * purpose: a snapshot that omitted a table would let exactly the kind of write this file exists to
     * forbid pass unnoticed.
     */
    private static final List<String> CEREMONY_TABLES = List.of(
            "draws", "draw_participants", "draw_allocations", "draw_events",
            "audit_events", "team_sessions", "batches", "jersey_colours", "events");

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

    private JsonNode runFairnessTest() {
        ApiClient.Response response = api.postAdmin("/api/admin/fairness-test/draws/" + DRAW);
        assertThat(response.status()).as("fairness test should succeed: %s", response.body()).isEqualTo(200);
        return response.json(objectMapper);
    }

    /**
     * The whole ceremony state, as data.
     *
     * Reads every row of every table into a list of maps, so the comparison is on content rather than on
     * counts. Row counts alone would miss an update in place — a changed draw status, a rewritten
     * allocation — which is precisely the failure mode that matters here.
     */
    private Map<String, List<Map<String, Object>>> snapshot() {
        Map<String, List<Map<String, Object>>> snapshot = new LinkedHashMap<>();
        for (String table : CEREMONY_TABLES) {
            snapshot.put(table, database.jdbc().queryForList("SELECT * FROM " + table + " ORDER BY id"));
        }
        return snapshot;
    }

    private static List<String> mapping(JsonNode result) {
        List<String> pairs = new ArrayList<>();
        result.path("assignments").forEach(assignment -> pairs.add(
                assignment.path("batchId").asLong() + ":" + assignment.path("colour").path("id").asLong()));
        return pairs;
    }

    // ------------------------------------------------------------------ safety

    @Nested
    @DisplayName("The official draw is untouched")
    class Safety {

        @Test
        @DisplayName("Five runs on a DRAFT draw leave every ceremony table byte-identical")
        void draftStateSurvivesRepeatedRuns() {
            Map<String, List<Map<String, Object>>> before = snapshot();

            for (int run = 0; run < 5; run++) {
                runFairnessTest();
            }

            assertThat(snapshot()).isEqualTo(before);
        }

        @Test
        @DisplayName("Five runs after a real lock leave the official allocations and commitment identical")
        void lockedStateSurvivesRepeatedRuns() {
            assertThat(api.lock(DRAW).status()).isEqualTo(200);
            assertThat(api.openCeremony(DRAW).status()).isEqualTo(200);

            Map<String, List<Map<String, Object>>> before = snapshot();
            String commitmentBefore = database.commitmentHash(DRAW);
            List<Long> allocatedBefore = database.allocatedColourIds(DRAW);

            for (int run = 0; run < 5; run++) {
                runFairnessTest();
            }

            assertThat(snapshot()).isEqualTo(before);
            assertThat(database.commitmentHash(DRAW)).isEqualTo(commitmentBefore);
            assertThat(database.allocatedColourIds(DRAW)).isEqualTo(allocatedBefore);
            assertThat(database.drawStatus(DRAW)).isEqualTo("LIVE");
            assertThat(database.countAllocations(DRAW)).isEqualTo(20);
        }

        @Test
        @DisplayName("A run writes no allocation, no audit entry and no live event")
        void nothingIsAppended() {
            int allocationsBefore = database.jdbc().queryForObject(
                    "SELECT COUNT(*) FROM draw_allocations", Integer.class);
            int auditBefore = database.jdbc().queryForObject(
                    "SELECT COUNT(*) FROM audit_events", Integer.class);
            int eventsBefore = database.jdbc().queryForObject(
                    "SELECT COUNT(*) FROM draw_events", Integer.class);

            runFairnessTest();

            // No audit row on purpose. An audit entry would be a write, and "changes nothing" is worth more
            // here than a log line about a rehearsal.
            assertThat(database.jdbc().queryForObject(
                    "SELECT COUNT(*) FROM draw_allocations", Integer.class)).isEqualTo(allocationsBefore);
            assertThat(database.jdbc().queryForObject(
                    "SELECT COUNT(*) FROM audit_events", Integer.class)).isEqualTo(auditBefore);
            assertThat(database.jdbc().queryForObject(
                    "SELECT COUNT(*) FROM draw_events", Integer.class)).isEqualTo(eventsBefore);
        }

        @Test
        @DisplayName("A run during a live ceremony does not disclose the official allocation")
        void doesNotEchoTheOfficialAllocation() {
            assertThat(api.lock(DRAW).status()).isEqualTo(200);

            List<Long> officialByBatch = new ArrayList<>();
            List<Long> batchIds = database.jdbc().queryForList(
                    "SELECT id FROM batches ORDER BY id", Long.class);
            batchIds.forEach(batchId -> officialByBatch.add(database.allocatedColourFor(DRAW, batchId)));

            // A fresh shuffle each time, so matching the official mapping by chance has probability 1/20!,
            // about 1 in 2.4e18. Across three runs it is not a test that can flake in any human timescale.
            for (int run = 0; run < 3; run++) {
                JsonNode result = runFairnessTest();
                List<Long> testByBatch = new ArrayList<>();
                batchIds.forEach(batchId -> result.path("assignments").forEach(assignment -> {
                    if (assignment.path("batchId").asLong() == batchId) {
                        testByBatch.add(assignment.path("colour").path("id").asLong());
                    }
                }));
                assertThat(testByBatch).hasSize(officialByBatch.size());
                assertThat(testByBatch)
                        .as("a fairness run must not reproduce the sealed official mapping")
                        .isNotEqualTo(officialByBatch);
            }
        }

        @Test
        @DisplayName("The endpoint requires the administrator credential")
        void unauthenticatedCallsAreRejected() {
            assertThat(api.postUnauthenticated("/api/admin/fairness-test/draws/" + DRAW).status())
                    .isEqualTo(401);
        }
    }

    // ------------------------------------------------------------------ it is the real engine

    @Nested
    @DisplayName("It is the production engine")
    class Engine {

        @Test
        @DisplayName("Every run is a valid one-to-one allocation of all twenty colours")
        void everyRunIsOneToOne() {
            for (int run = 0; run < 5; run++) {
                JsonNode result = runFairnessTest();
                JsonNode summary = result.path("summary");

                assertThat(summary.path("teams").asInt()).isEqualTo(20);
                assertThat(summary.path("coloursOffered").asInt()).isEqualTo(20);
                assertThat(summary.path("coloursUsed").asInt()).isEqualTo(20);
                assertThat(summary.path("uniqueAssignments").asInt()).isEqualTo(20);
                assertThat(summary.path("duplicateColours").asInt()).isZero();
                assertThat(summary.path("unassignedTeams").asInt()).isZero();
                assertThat(summary.path("validOneToOne").asBoolean()).isTrue();

                List<String> pairs = mapping(result);
                assertThat(pairs).hasSize(20).doesNotHaveDuplicates();
                assertThat(pairs.stream().map(pair -> pair.split(":")[1]).distinct().count()).isEqualTo(20);
            }
        }

        @Test
        @DisplayName("It reports the same frozen algorithm version the official draw records")
        void algorithmVersionMatchesTheOfficialDraw() {
            String fromFairnessTest = runFairnessTest().path("algorithm").asText();

            api.lock(DRAW);
            String fromOfficialDraw = database.jdbc().queryForObject(
                    "SELECT algorithm_version FROM draws WHERE draw_code = ?", String.class, DRAW);

            assertThat(fromFairnessTest).isEqualTo("RCC_SECURE_SHUFFLE_V1");
            assertThat(fromFairnessTest).isEqualTo(fromOfficialDraw);
        }

        @Test
        @DisplayName("Each run shuffles again rather than repeating the last result")
        void runsAreIndependent() {
            Set<String> distinct = new java.util.HashSet<>();
            for (int run = 0; run < 5; run++) {
                distinct.add(String.join(",", mapping(runFairnessTest())));
            }

            // Five identical mappings would mean the shuffle is not running per request. The chance of that
            // happening legitimately is (1/20!)^4 — a number with 74 zeros after the decimal point.
            assertThat(distinct).hasSizeGreaterThan(1);
        }

        @Test
        @DisplayName("The result is explicitly marked unofficial")
        void resultIsMarkedUnofficial() {
            JsonNode result = runFairnessTest();

            assertThat(result.path("official").asBoolean()).isFalse();
            assertThat(result.path("runId").asText()).isNotBlank();
            assertThat(result.path("ranAt").asText()).isNotBlank();
        }

        @Test
        @DisplayName("Ineligible batches are excluded, exactly as the official lock excludes them")
        void ineligibleBatchesAreExcluded() {
            database.setEligibility(2016, "WITHDRAWN");
            database.setEligibility(2017, "DISQUALIFIED");

            JsonNode result = runFairnessTest();

            assertThat(result.path("summary").path("teams").asInt()).isEqualTo(18);
            assertThat(result.path("summary").path("validOneToOne").asBoolean()).isTrue();
            assertThat(result.path("unusedColours")).hasSize(2);

            List<String> names = new ArrayList<>();
            result.path("assignments").forEach(assignment ->
                    names.add(assignment.path("displayName").asText()));
            assertThat(names).doesNotContain("2016 A/L", "2017 A/L");
        }

        @Test
        @DisplayName("Refused, with a reason, when the data could not produce a valid draw")
        void refusedWhenColoursAreShort() {
            for (int slot = 1; slot <= 3; slot++) {
                database.setColourActive(slot, false);
            }

            ApiClient.Response response = api.postAdmin("/api/admin/fairness-test/draws/" + DRAW);

            assertThat(response.status()).isEqualTo(409);
            assertThat(response.json(objectMapper).path("code").asText()).isEqualTo("NOT_ENOUGH_COLOURS");
        }
    }
}
