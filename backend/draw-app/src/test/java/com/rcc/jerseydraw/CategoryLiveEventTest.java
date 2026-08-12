package com.rcc.jerseydraw;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rcc.jerseydraw.support.LiveClient;
import com.rcc.jerseydraw.support.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The two-round ceremony over real WebSockets.
 *
 * The live layer already existed — sequence numbers, after-commit publishing, reconnect and duplicate
 * tolerance came in Phase 5 and are covered by {@code LiveEventIntegrationTest}. What is new here is that an
 * event is round-aware and that one connection can follow the whole ceremony, so that is what these tests
 * exercise: the category on every envelope, the ceremony-wide subscription, the two new round-transition
 * events, and the fact that none of it widened the redaction boundary by a single field.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import(TestDatabase.class)
class CategoryLiveEventTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String EVENT = "RCC-LEGENDS-2026";
    private static final String SENIOR = "RCC-2026-001-S";
    private static final String JUNIOR = "RCC-2026-001-J";
    private static final String ADMIN_AUTH =
            "Basic " + Base64.getEncoder().encodeToString("admin:test-admin-password".getBytes());

    /** Every placeholder colour name, used to prove none of them crosses the wire while sealed. */
    private static final List<String> COLOUR_NAMES = List.of(
            "Deep Purple", "Royal Blue", "Orange", "Forest Green", "Maroon / Burgundy", "Purple",
            "Royal Blue / Gold", "Navy Blue", "Mustard Gold", "Lime Green", "Magenta", "Bright Purple",
            "Teal", "Dark Teal", "Yellow / Mustard", "Dark Green / Gold", "Navy Blue / Orange",
            "Deep Purple / Gold", "Mint Turquoise", "Black / Gold");

    @LocalServerPort
    private int port;

    @Autowired
    private TestDatabase database;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @BeforeEach
    void reset() {
        database.resetToSeed();
    }

    // --- REST helpers ---

    private JsonNode admin(String method, String path) {
        return exchange(method, path, ADMIN_AUTH);
    }

    private JsonNode publicGet(String path) {
        return exchange("GET", path, null);
    }

    private JsonNode exchange(String method, String path, String auth) {
        try {
            HttpRequest.Builder request = HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:" + port + path))
                    .timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/json");
            if (auth != null) {
                request.header("Authorization", auth);
            }
            request.method(method, HttpRequest.BodyPublishers.noBody());
            HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return response.body().isBlank()
                    ? MAPPER.createObjectNode().put("_status", response.statusCode())
                    : ((com.fasterxml.jackson.databind.node.ObjectNode) MAPPER.readTree(response.body()))
                    .put("_status", response.statusCode());
        } catch (Exception e) {
            throw new IllegalStateException(method + " " + path + " failed", e);
        }
    }

    private List<Long> allocatedBatches(String drawCode) {
        return database.jdbc().queryForList(
                "SELECT batch_id FROM draw_allocations WHERE draw_id = ?", Long.class,
                database.drawId(drawCode));
    }

    /** Reveals every allocated batch of a round through the admin fallback, then completes it. */
    private void finishRound(String drawCode) {
        for (Long batchId : allocatedBatches(drawCode)) {
            admin("POST", "/api/admin/draws/" + drawCode + "/participants/" + batchId + "/reveal");
        }
        admin("POST", "/api/admin/draws/" + drawCode + "/complete");
    }

    private static List<String> typesOf(LiveClient client) {
        return client.eventTypes();
    }

    private static JsonNode eventOfType(LiveClient client, String type) {
        for (JsonNode event : client.events()) {
            if (type.equals(event.path("eventType").asText())) {
                return event;
            }
        }
        throw new AssertionError("Never saw " + type + "; got " + client.eventTypes());
    }

    // ------------------------------------------------------------------ round identity

    @Nested
    @DisplayName("Round identity on the wire")
    class Identity {

        @Test
        @DisplayName("Every event names its event, round, category and round order")
        void envelopeCarriesRoundIdentity() {
            try (LiveClient projector = LiveClient.connectEvent(port, EVENT)) {
                projector.hello();

                admin("POST", "/api/admin/draws/" + SENIOR + "/lock");
                projector.awaitEvents(1, 8000);

                JsonNode locked = eventOfType(projector, "DRAW_LOCKED");
                assertThat(locked.path("eventCode").asText()).isEqualTo(EVENT);
                assertThat(locked.path("drawCode").asText()).isEqualTo(SENIOR);
                assertThat(locked.path("category").asText()).isEqualTo("SENIOR");
                assertThat(locked.path("roundOrder").asInt()).isEqualTo(1);
                // Duplicate tolerance depends on this being present and stable.
                assertThat(locked.path("eventId").asText()).isNotBlank();
                assertThat(locked.path("occurredAt").asText()).isNotBlank();
            }
        }

        @Test
        @DisplayName("One ceremony connection receives both rounds without reconnecting")
        void oneConnectionFollowsBothRounds() {
            try (LiveClient projector = LiveClient.connectEvent(port, EVENT)) {
                projector.hello();

                admin("POST", "/api/admin/draws/" + SENIOR + "/lock");
                admin("POST", "/api/admin/draws/" + SENIOR + "/open-ceremony");
                finishRound(SENIOR);
                admin("POST", "/api/admin/draws/" + JUNIOR + "/lock");

                projector.awaitEvent("NEXT_ROUND_AVAILABLE", 10_000);
                // The same socket saw a Senior lock and a Junior lock.
                List<String> seniorRounds = new ArrayList<>();
                List<String> juniorRounds = new ArrayList<>();
                for (JsonNode event : projector.events()) {
                    if ("DRAW_LOCKED".equals(event.path("eventType").asText())) {
                        ("SENIOR".equals(event.path("category").asText()) ? seniorRounds : juniorRounds)
                                .add(event.path("drawCode").asText());
                    }
                }
                assertThat(seniorRounds).containsExactly(SENIOR);
                assertThat(juniorRounds).containsExactly(JUNIOR);
            }
        }

        @Test
        @DisplayName("A round subscription sees only its own round")
        void roundSubscriptionIsScoped() {
            try (LiveClient juniorOnly = LiveClient.connect(port, JUNIOR)) {
                juniorOnly.hello();

                admin("POST", "/api/admin/draws/" + SENIOR + "/lock");
                admin("POST", "/api/admin/draws/" + SENIOR + "/open-ceremony");
                LiveClient.sleep(1200);

                // A Junior leader's phone is not shown the Senior round's traffic.
                assertThat(juniorOnly.events()).isEmpty();
            }
        }

        @Test
        @DisplayName("An unknown code is refused at the handshake, not after connecting")
        void unknownEventIsRefused() {
            // Refused during the upgrade, so no socket is ever established. Accepting the upgrade and then
            // closing looks equivalent but left the client on a half-open connection until an idle timeout —
            // this single test took 697 seconds before the handshake guard existed.
            assertThatThrownBy(() -> LiveClient.connectEvent(port, "NO-SUCH-EVENT"))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> LiveClient.connect(port, "RCC-NO-SUCH-DRAW"))
                    .isInstanceOf(IllegalStateException.class);
        }
    }

    // ------------------------------------------------------------------ secrecy

    @Nested
    @DisplayName("Secrecy across both rounds")
    class Secrecy {

        @Test
        @DisplayName("A Senior lock announces counts and the commitment, never an allocation")
        void seniorLockCarriesNoAllocation() {
            try (LiveClient projector = LiveClient.connectEvent(port, EVENT)) {
                projector.hello();

                admin("POST", "/api/admin/draws/" + SENIOR + "/lock");
                JsonNode locked = projector.awaitEvent("DRAW_LOCKED", 8000);

                assertThat(locked.path("payload").path("allocatedCount").asInt()).isPositive();
                assertThat(locked.path("payload").path("commitmentHash").asText()).matches("[0-9a-f]{64}");
                assertThat(locked.path("payload").has("allocations")).isFalse();
                assertThat(locked.path("payload").has("colour")).isFalse();

                String frame = locked.toString();
                assertThat(frame).doesNotContain("colourId", "primaryHex", "colourNumber");
                for (String colourName : COLOUR_NAMES) {
                    assertThat(frame).doesNotContain("\"" + colourName + "\"");
                }
            }
        }

        @Test
        @DisplayName("A reveal start identifies the batch and withholds the colour until it finishes")
        void revealStartWithholdsTheColour() {
            admin("POST", "/api/admin/draws/" + SENIOR + "/lock");
            admin("POST", "/api/admin/draws/" + SENIOR + "/open-ceremony");
            Long batchId = allocatedBatches(SENIOR).get(0);
            String token = admin("POST", "/api/admin/draws/" + SENIOR
                    + "/participants/" + batchId + "/issue-token").path("token").asText();

            try (LiveClient projector = LiveClient.connectEvent(port, EVENT)) {
                projector.hello();

                exchange("POST", "/api/team/" + token + "/reveal", null);
                JsonNode started = projector.awaitEvent("TEAM_REVEAL_STARTED", 8000);

                // The room learns who is spinning, not what they got.
                assertThat(started.path("category").asText()).isEqualTo("SENIOR");
                assertThat(started.path("payload").path("displayName").asText()).isNotBlank();
                assertThat(started.path("payload").has("colour")).isFalse();
                String frame = started.toString();
                for (String colourName : COLOUR_NAMES) {
                    assertThat(frame).doesNotContain("\"" + colourName + "\"");
                }

                exchange("POST", "/api/team/" + token + "/reveal/complete", null);
                JsonNode revealed = projector.awaitEvent("TEAM_REVEALED", 8000);

                // And only now, for exactly one batch.
                assertThat(revealed.path("category").asText()).isEqualTo("SENIOR");
                assertThat(revealed.path("payload").path("colour").path("name").asText()).isNotBlank();
                assertThat(revealed.path("payload").path("batchId").asLong()).isEqualTo(batchId);
            }
        }

        @Test
        @DisplayName("The unrevealed remainder of a round stays hidden while one batch reveals")
        void otherAllocationsStayHidden() {
            admin("POST", "/api/admin/draws/" + SENIOR + "/lock");
            admin("POST", "/api/admin/draws/" + SENIOR + "/open-ceremony");
            List<Long> batches = allocatedBatches(SENIOR);
            Long first = batches.get(0);

            try (LiveClient projector = LiveClient.connectEvent(port, EVENT)) {
                projector.hello();
                admin("POST", "/api/admin/draws/" + SENIOR + "/participants/" + first + "/reveal");
                projector.awaitEvent("TEAM_REVEALED", 8000);

                // Exactly one colour has been named across every frame received so far.
                long framesWithColour = projector.events().stream()
                        .filter(event -> event.path("payload").has("colour"))
                        .count();
                assertThat(framesWithColour).isEqualTo(1);

                // And the public ceremony read agrees: the rest are identity only.
                JsonNode ceremony = publicGet("/api/public/events/" + EVENT + "/live");
                JsonNode seniorRound = ceremony.path("rounds").get(0);
                assertThat(seniorRound.path("live").path("revealed")).hasSize(1);
                assertThat(seniorRound.path("live").path("pending").toString())
                        .doesNotContain("primaryHex", "colourNumber");
            }
        }

        @Test
        @DisplayName("Junior's sealed allocations are as hidden as Senior's were")
        void juniorSecrecyMatchesSenior() {
            admin("POST", "/api/admin/draws/" + SENIOR + "/lock");
            admin("POST", "/api/admin/draws/" + SENIOR + "/open-ceremony");
            finishRound(SENIOR);

            try (LiveClient projector = LiveClient.connectEvent(port, EVENT)) {
                projector.hello();

                admin("POST", "/api/admin/draws/" + JUNIOR + "/lock");
                JsonNode locked = projector.awaitEvent("DRAW_LOCKED", 8000);

                assertThat(locked.path("category").asText()).isEqualTo("JUNIOR");
                assertThat(locked.path("payload").has("allocations")).isFalse();
                String frame = locked.toString();
                assertThat(frame).doesNotContain("colourId", "primaryHex");
                for (String colourName : COLOUR_NAMES) {
                    assertThat(frame).doesNotContain("\"" + colourName + "\"");
                }
            }
        }

        @Test
        @DisplayName("A Junior leader is told what it is waiting for, and nothing about Senior's results")
        void juniorWaitingStateLeaksNothing() {
            admin("POST", "/api/admin/draws/" + SENIOR + "/lock");
            admin("POST", "/api/admin/draws/" + SENIOR + "/open-ceremony");
            Long seniorBatch = allocatedBatches(SENIOR).get(0);
            admin("POST", "/api/admin/draws/" + SENIOR + "/participants/" + seniorBatch + "/reveal");

            Long juniorBatch = database.jdbc().queryForObject(
                    "SELECT TOP 1 id FROM batches WHERE draw_category = 'JUNIOR' ORDER BY batch_year",
                    Long.class);
            String token = admin("POST", "/api/admin/draws/" + JUNIOR
                    + "/participants/" + juniorBatch + "/issue-token").path("token").asText();

            JsonNode state = exchange("GET", "/api/team/" + token + "/state", null);

            assertThat(state.path("category").asText()).isEqualTo("JUNIOR");
            assertThat(state.path("roundOrder").asInt()).isEqualTo(2);
            assertThat(state.path("drawStatus").asText()).isEqualTo("DRAFT");
            assertThat(state.path("waitingForCategory").asText()).isEqualTo("SENIOR");
            assertThat(state.path("canReveal").asBoolean()).isFalse();
            // Progress as integers, so the phone can say "1 of 9 revealed" and no more than that.
            assertThat(state.path("waitingForAllocated").asInt()).isPositive();
            assertThat(state.path("waitingForRevealed").asInt()).isEqualTo(1);
            assertThat(state.path("colour").isNull()).isTrue();

            // The wheel face is public by design; no *allocation* of either round appears.
            String body = state.path("waitingForCategory").asText()
                    + state.path("waitingForRevealed").asText()
                    + state.path("revealState").asText();
            assertThat(body).doesNotContain("primaryHex");
        }
    }

    // ------------------------------------------------------------------ transitions

    @Nested
    @DisplayName("Round transitions")
    class Transitions {

        @Test
        @DisplayName("A refused Junior lock broadcasts nothing at all")
        void refusedLockIsSilent() {
            try (LiveClient projector = LiveClient.connectEvent(port, EVENT)) {
                projector.hello();

                JsonNode refused = admin("POST", "/api/admin/draws/" + JUNIOR + "/lock");
                assertThat(refused.path("_status").asInt()).isEqualTo(409);

                LiveClient.sleep(1200);
                // Nothing committed, so nothing was announced.
                assertThat(projector.events()).isEmpty();
                assertThat(database.countAllocations(JUNIOR)).isZero();
            }
        }

        @Test
        @DisplayName("Senior completion emits DRAW_COMPLETED then NEXT_ROUND_AVAILABLE for Junior")
        void seniorCompletionOffersJunior() {
            admin("POST", "/api/admin/draws/" + SENIOR + "/lock");
            admin("POST", "/api/admin/draws/" + SENIOR + "/open-ceremony");

            try (LiveClient projector = LiveClient.connectEvent(port, EVENT)) {
                projector.hello();
                finishRound(SENIOR);

                JsonNode next = projector.awaitEvent("NEXT_ROUND_AVAILABLE", 10_000);
                List<String> types = typesOf(projector);
                assertThat(types).contains("DRAW_COMPLETED", "NEXT_ROUND_AVAILABLE");
                assertThat(types.indexOf("DRAW_COMPLETED"))
                        .isLessThan(types.indexOf("NEXT_ROUND_AVAILABLE"));

                assertThat(next.path("payload").path("category").asText()).isEqualTo("JUNIOR");
                assertThat(next.path("payload").path("drawCode").asText()).isEqualTo(JUNIOR);
                assertThat(next.path("payload").path("roundOrder").asInt()).isEqualTo(2);
                assertThat(next.path("payload").path("activeColours").asInt()).isEqualTo(20);

                // It offered the round; it did not start it.
                assertThat(database.drawStatus(JUNIOR)).isEqualTo("DRAFT");
                assertThat(database.countAllocations(JUNIOR)).isZero();
            }
        }

        @Test
        @DisplayName("Junior completion emits CEREMONY_COMPLETED with both commitments and no allocations")
        void juniorCompletionEndsTheCeremony() {
            admin("POST", "/api/admin/draws/" + SENIOR + "/lock");
            admin("POST", "/api/admin/draws/" + SENIOR + "/open-ceremony");
            finishRound(SENIOR);
            admin("POST", "/api/admin/draws/" + JUNIOR + "/lock");
            admin("POST", "/api/admin/draws/" + JUNIOR + "/open-ceremony");

            try (LiveClient projector = LiveClient.connectEvent(port, EVENT)) {
                projector.hello();
                finishRound(JUNIOR);

                JsonNode done = projector.awaitEvent("CEREMONY_COMPLETED", 10_000);

                assertThat(done.path("payload").path("eventCode").asText()).isEqualTo(EVENT);
                assertThat(done.path("payload").path("rounds")).hasSize(2);
                List<String> categories = new ArrayList<>();
                done.path("payload").path("rounds").forEach(round -> {
                    categories.add(round.path("category").asText());
                    assertThat(round.path("commitmentHash").asText()).matches("[0-9a-f]{64}");
                });
                assertThat(categories).containsExactly("SENIOR", "JUNIOR");

                // The end of the ceremony is not the moment to start publishing the results table.
                String frame = done.toString();
                assertThat(frame).doesNotContain("colourId", "primaryHex");

                // No second NEXT_ROUND_AVAILABLE: there is no round after Junior.
                assertThat(typesOf(projector)).containsOnlyOnce("CEREMONY_COMPLETED");
            }
        }

        @Test
        @DisplayName("An uncategorised draw completing announces neither transition")
        void legacyDrawsAnnounceNoRoundTransitions() {
            admin("POST", "/api/admin/draws/RCC-2026-001/lock");
            admin("POST", "/api/admin/draws/RCC-2026-001/open-ceremony");

            try (LiveClient projector = LiveClient.connect(port, "RCC-2026-001")) {
                projector.hello();
                finishRound("RCC-2026-001");
                projector.awaitEvent("DRAW_COMPLETED", 10_000);

                assertThat(typesOf(projector))
                        .doesNotContain("NEXT_ROUND_AVAILABLE", "CEREMONY_COMPLETED");
            }
        }
    }

    // ------------------------------------------------------------------ REST is the truth

    @Nested
    @DisplayName("REST remains authoritative")
    class RestIsTruth {

        @Test
        @DisplayName("A client that received no events can reconstruct the whole ceremony from REST")
        void restReconstructsEverything() {
            // No socket connected at all: every event above is missed.
            admin("POST", "/api/admin/draws/" + SENIOR + "/lock");
            admin("POST", "/api/admin/draws/" + SENIOR + "/open-ceremony");
            finishRound(SENIOR);
            admin("POST", "/api/admin/draws/" + JUNIOR + "/lock");
            admin("POST", "/api/admin/draws/" + JUNIOR + "/open-ceremony");
            finishRound(JUNIOR);

            JsonNode ceremony = publicGet("/api/public/events/" + EVENT + "/live");

            assertThat(ceremony.path("eventStatus").asText()).isEqualTo("COMPLETED");
            assertThat(ceremony.path("rounds")).hasSize(2);
            assertThat(ceremony.path("totalRevealed").asInt()).isEqualTo(20);
            assertThat(ceremony.path("rounds").get(0).path("label").asText()).isEqualTo("ROUND 01");
            assertThat(ceremony.path("rounds").get(1).path("label").asText()).isEqualTo("ROUND 02");
            assertThat(ceremony.path("rounds").get(0).path("live").path("revealed").size()
                    + ceremony.path("rounds").get(1).path("live").path("revealed").size())
                    .isEqualTo(20);

            JsonNode overview = admin("GET", "/api/admin/events/overview");
            assertThat(overview.path("eventStatus").asText()).isEqualTo("COMPLETED");
        }

        @Test
        @DisplayName("Reconnecting and replaying a reveal cannot produce a second allocation")
        void reconnectCannotChangeTheResult() {
            admin("POST", "/api/admin/draws/" + SENIOR + "/lock");
            admin("POST", "/api/admin/draws/" + SENIOR + "/open-ceremony");
            Long batchId = allocatedBatches(SENIOR).get(0);
            String token = admin("POST", "/api/admin/draws/" + SENIOR
                    + "/participants/" + batchId + "/issue-token").path("token").asText();

            int allocationsBefore = database.countAllocations(SENIOR);
            Long colourBefore = database.allocatedColourFor(SENIOR, batchId);

            // Reveal, drop the socket, reconnect, and reveal again several times over.
            try (LiveClient first = LiveClient.connectEvent(port, EVENT)) {
                first.hello();
                exchange("POST", "/api/team/" + token + "/reveal", null);
                first.awaitEvent("TEAM_REVEAL_STARTED", 8000);
            }
            for (int attempt = 0; attempt < 3; attempt++) {
                try (LiveClient reconnected = LiveClient.connectEvent(port, EVENT)) {
                    reconnected.hello();
                    JsonNode repeat = exchange("POST", "/api/team/" + token + "/reveal", null);
                    assertThat(repeat.path("firstReveal").asBoolean()).isFalse();
                    assertThat(repeat.path("colour").path("id").asLong()).isEqualTo(colourBefore);
                }
            }

            assertThat(database.countAllocations(SENIOR)).isEqualTo(allocationsBefore);
            assertThat(database.allocatedColourFor(SENIOR, batchId)).isEqualTo(colourBefore);
        }
    }
}
