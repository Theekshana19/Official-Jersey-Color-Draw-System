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
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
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
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The live layer, over real sockets against a real server and a real database.
 *
 * Runs on a random port rather than with MockMvc, because everything worth testing here is a property of the
 * transport: that events arrive, in order, redacted, to many clients at once, and that the sequence numbers
 * clients depend on survive a restart.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import(TestDatabase.class)
class LiveEventIntegrationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String DRAW = "RCC-2026-001";
    private static final String ADMIN_AUTH =
            "Basic " + Base64.getEncoder().encodeToString("admin:test-admin-password".getBytes());

    /** The twenty placeholder colour names, used to prove none of them leaks over the socket. */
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

    // --- REST helpers -----------------------------------------------------------------------------

    private JsonNode admin(String method, String path, String body) {
        return exchange(port, method, path, body, ADMIN_AUTH);
    }

    private JsonNode team(String method, String path) {
        return exchange(port, method, path, null, null);
    }

    private JsonNode exchange(int serverPort, String method, String path, String body, String auth) {
        try {
            HttpRequest.Builder request = HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:" + serverPort + path))
                    .timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/json");
            if (auth != null) {
                request.header("Authorization", auth);
            }
            request.method(method, body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body));

            HttpResponse<String> response = http.send(request.build(),
                    HttpResponse.BodyHandlers.ofString());
            return response.body().isBlank()
                    ? MAPPER.createObjectNode().put("status", response.statusCode())
                    : ((com.fasterxml.jackson.databind.node.ObjectNode) MAPPER.readTree(response.body()))
                    .put("_status", response.statusCode());
        } catch (Exception e) {
            throw new IllegalStateException(method + " " + path + " failed", e);
        }
    }

    private void lockAndOpen() {
        admin("POST", "/api/admin/draws/" + DRAW + "/lock", null);
        admin("POST", "/api/admin/draws/" + DRAW + "/open-ceremony", null);
    }

    private String tokenFor(long batchId) {
        return admin("POST", "/api/admin/draws/" + DRAW + "/participants/" + batchId + "/issue-token",
                null).path("token").asText();
    }

    // ------------------------------------------------------------------ event delivery

    @Nested
    @DisplayName("Event delivery")
    class Delivery {

        @Test
        @DisplayName("A connecting client is told the current sequence before any event")
        void helloCarriesTheCurrentSequence() {
            try (LiveClient client = LiveClient.connect(port, DRAW)) {
                LiveClient.sleep(300);
                JsonNode hello = client.hello();

                assertThat(hello.path("drawCode").asText()).isEqualTo(DRAW);
                assertThat(hello.path("currentSequence").asLong()).isZero();
                assertThat(hello.path("note").asText()).contains("Commands go over REST");
            }
        }

        @Test
        @DisplayName("Commands over REST produce events over the socket, in order")
        void commandsProduceOrderedEvents() {
            try (LiveClient client = LiveClient.connect(port, DRAW)) {
                LiveClient.sleep(300);

                admin("POST", "/api/admin/draws/" + DRAW + "/lock", null);
                admin("POST", "/api/admin/draws/" + DRAW + "/open-ceremony", null);
                admin("PUT", "/api/admin/draws/" + DRAW + "/participants/15/attendance",
                        "{\"attendanceStatus\":\"READY\"}");

                client.awaitEvents(3, 8000);

                assertThat(client.eventTypes()).containsExactly(
                        "DRAW_LOCKED", "CEREMONY_OPENED", "TEAM_ATTENDANCE_CHANGED");

                List<Long> sequences = client.events().stream()
                        .map(event -> event.path("sequenceNumber").asLong())
                        .toList();
                assertThat(sequences).isEqualTo(List.of(1L, 2L, 3L));
            }
        }

        @Test
        @DisplayName("A reveal produces a start event, then a revealed event when the animation finishes")
        void revealProducesTwoEvents() {
            lockAndOpen();
            String token = tokenFor(15);

            try (LiveClient client = LiveClient.connect(port, DRAW)) {
                LiveClient.sleep(300);

                team("POST", "/api/team/" + token + "/reveal");
                JsonNode started = client.awaitEvent("TEAM_REVEAL_STARTED", 8000);

                assertThat(started.path("payload").path("displayName").asText()).isEqualTo("2016 A/L");
                // The whole point of the two-stage reveal: the room does not learn the answer yet.
                assertThat(started.path("payload").has("colour")).isFalse();

                team("POST", "/api/team/" + token + "/reveal/complete");
                JsonNode revealed = client.awaitEvent("TEAM_REVEALED", 8000);

                assertThat(revealed.path("payload").path("colour").path("name").asText()).isNotBlank();
                assertThat(revealed.path("payload").path("method").asText()).isEqualTo("LIVE_SPIN");
                // No counts on the payload by design — consumers re-read the snapshot, which is where the
                // authoritative tally lives. See DrawLiveEvent.StatePayload for why.
                assertThat(revealed.path("payload").has("counts")).isFalse();
                assertThat(team("GET", "/api/public/draws/" + DRAW + "/live")
                        .path("counts").path("revealed").asInt()).isEqualTo(1);
            }
        }

        @Test
        @DisplayName("Every connected client receives the same events")
        void allClientsSeeTheSameEvents() {
            List<LiveClient> clients = new ArrayList<>();
            try {
                for (int i = 0; i < 5; i++) {
                    clients.add(LiveClient.connect(port, DRAW));
                }
                LiveClient.sleep(400);

                admin("POST", "/api/admin/draws/" + DRAW + "/lock", null);

                for (LiveClient client : clients) {
                    client.awaitEvents(1, 8000);
                    assertThat(client.eventTypes()).containsExactly("DRAW_LOCKED");
                }
            } finally {
                clients.forEach(LiveClient::close);
            }
        }

        @Test
        @DisplayName("A client connecting late is not sent the events it missed")
        void lateClientGetsNoHistory() {
            admin("POST", "/api/admin/draws/" + DRAW + "/lock", null);
            admin("POST", "/api/admin/draws/" + DRAW + "/open-ceremony", null);

            try (LiveClient client = LiveClient.connect(port, DRAW)) {
                LiveClient.sleep(500);

                // History is not replayed; the client is told where the server is and re-reads REST.
                assertThat(client.events()).isEmpty();
                assertThat(client.hello().path("currentSequence").asLong()).isEqualTo(2L);
            }
        }

        @Test
        @DisplayName("A rolled-back command broadcasts nothing")
        void failedCommandsAreSilent() {
            try (LiveClient client = LiveClient.connect(port, DRAW)) {
                LiveClient.sleep(300);

                // Completing an unlocked draw fails; no client should hear about it.
                JsonNode response = admin("POST", "/api/admin/draws/" + DRAW + "/complete", null);
                assertThat(response.path("_status").asInt()).isEqualTo(409);

                LiveClient.sleep(600);
                assertThat(client.events()).isEmpty();
            }
        }

        @Test
        @DisplayName("PING is answered, so an idle socket can be kept alive")
        void pingIsAnswered() {
            try (LiveClient client = LiveClient.connect(port, DRAW)) {
                LiveClient.sleep(200);
                client.send("{\"type\":\"PING\"}");
                LiveClient.sleep(500);

                assertThat(client.allFrames().stream()
                        .anyMatch(frame -> "PONG".equals(frame.path("eventType").asText()))).isTrue();
            }
        }
    }

    // ------------------------------------------------------------------ redaction

    @Nested
    @DisplayName("Redaction over the socket")
    class Redaction {

        @Test
        @DisplayName("No event before a reveal completes carries any colour")
        void noColourLeaksBeforeReveal() {
            try (LiveClient client = LiveClient.connect(port, DRAW)) {
                LiveClient.sleep(300);

                admin("POST", "/api/admin/draws/" + DRAW + "/lock", null);
                admin("POST", "/api/admin/draws/" + DRAW + "/open-ceremony", null);
                String token = tokenFor(15);
                team("POST", "/api/team/" + token + "/reveal");
                client.awaitEvent("TEAM_REVEAL_STARTED", 8000);

                String everything = client.allFrames().toString();
                assertThat(everything).doesNotContain("primaryHex", "colourId");
                for (String colourName : COLOUR_NAMES) {
                    assertThat(everything)
                            .as("no event before TEAM_REVEALED may name colour %s", colourName)
                            .doesNotContain("\"" + colourName + "\"");
                }
                // And the nonce is never on the wire at all.
                String nonce = database.jdbc().queryForObject(
                        "SELECT commitment_nonce FROM draws WHERE draw_code = ?", String.class, DRAW);
                assertThat(everything).doesNotContain(nonce);
            }
        }

        @Test
        @DisplayName("A completed reveal names exactly one colour: the one just shown")
        void onlyTheRevealedColourAppears() {
            lockAndOpen();
            String token = tokenFor(15);

            try (LiveClient client = LiveClient.connect(port, DRAW)) {
                LiveClient.sleep(300);
                team("POST", "/api/team/" + token + "/reveal");
                team("POST", "/api/team/" + token + "/reveal/complete");
                JsonNode revealed = client.awaitEvent("TEAM_REVEALED", 8000);

                String shown = revealed.path("payload").path("colour").path("name").asText();
                long namesPresent = COLOUR_NAMES.stream()
                        .filter(name -> client.allFrames().toString().contains("\"" + name + "\""))
                        .count();

                assertThat(shown).isIn(COLOUR_NAMES);
                assertThat(namesPresent).isEqualTo(1);
            }
        }

        @Test
        @DisplayName("The socket cannot be used to change anything")
        void theSocketHasNoAuthority() {
            lockAndOpen();

            try (LiveClient client = LiveClient.connect(port, DRAW)) {
                LiveClient.sleep(200);

                // Everything a hostile client might try. None of it is a command the server understands.
                client.send("{\"type\":\"REVEAL\",\"batchId\":15}");
                client.send("{\"type\":\"LOCK\"}");
                client.send("{\"type\":\"COMPLETE\"}");
                client.send("{\"type\":\"IDENTIFY\",\"token\":\"not-a-real-token\"}");
                client.send("garbage not json");
                LiveClient.sleep(800);

                assertThat(client.events()).isEmpty();
                assertThat(database.drawStatus(DRAW)).isEqualTo("LIVE");
                assertThat(database.jdbc().queryForObject(
                        "SELECT COUNT(*) FROM draw_participants WHERE reveal_status <> 'UNREVEALED'",
                        Integer.class)).isZero();
                assertThat(client.isOpen()).as("an unrecognised frame is ignored, not fatal").isTrue();
            }
        }

        @Test
        @DisplayName("A valid token identifies the connection and announces it")
        void identifyAnnouncesTheTeam() {
            lockAndOpen();
            String token = tokenFor(15);

            try (LiveClient client = LiveClient.connect(port, DRAW)) {
                LiveClient.sleep(300);
                client.identify(token);

                JsonNode connected = client.awaitEvent("TEAM_CONNECTED", 8000);
                assertThat(connected.path("payload").path("batchId").asLong()).isEqualTo(15L);
                assertThat(connected.path("payload").path("displayName").asText()).isEqualTo("2016 A/L");
                assertThat(connected.path("payload").has("colour")).isFalse();
            }
        }
    }

    // ------------------------------------------------------------------ sequence durability

    @Nested
    @DisplayName("Sequence numbers")
    class Sequences {

        @Test
        @DisplayName("Sequence numbers are persisted, so they survive a restart")
        void sequencesArePersisted() {
            admin("POST", "/api/admin/draws/" + DRAW + "/lock", null);
            admin("POST", "/api/admin/draws/" + DRAW + "/open-ceremony", null);

            Long stored = database.jdbc().queryForObject(
                    "SELECT live_event_sequence FROM draws WHERE draw_code = ?", Long.class, DRAW);
            assertThat(stored).isEqualTo(2L);

            // The durable event log matches, which is what a fresh JVM reads its baseline from.
            List<Long> logged = database.jdbc().queryForList("""
                    SELECT e.sequence_number FROM draw_events e
                    JOIN draws d ON d.id = e.draw_id
                    WHERE d.draw_code = ? ORDER BY e.sequence_number
                    """, Long.class, DRAW);
            assertThat(logged).isEqualTo(List.of(1L, 2L));
        }

        @Test
        @DisplayName("Concurrent commands never share a sequence number")
        void concurrentCommandsGetDistinctSequences() throws Exception {
            lockAndOpen();
            List<Long> batchIds = database.jdbc().queryForList(
                    "SELECT id FROM batches ORDER BY batch_year", Long.class);

            // Twelve attendance changes at once, all touching the same draw's counter.
            ExecutorService pool = Executors.newFixedThreadPool(12);
            CountDownLatch start = new CountDownLatch(1);
            List<Callable<Object>> work = new ArrayList<>();
            for (int i = 0; i < 12; i++) {
                long batchId = batchIds.get(i);
                work.add(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return admin("PUT", "/api/admin/draws/" + DRAW + "/participants/" + batchId
                            + "/attendance", "{\"attendanceStatus\":\"READY\"}");
                });
            }
            List<Future<Object>> futures = new ArrayList<>();
            work.forEach(task -> futures.add(pool.submit(task)));
            start.countDown();
            for (Future<Object> future : futures) {
                future.get(60, TimeUnit.SECONDS);
            }
            pool.shutdownNow();

            List<Long> sequences = database.jdbc().queryForList("""
                    SELECT e.sequence_number FROM draw_events e
                    JOIN draws d ON d.id = e.draw_id WHERE d.draw_code = ?
                    """, Long.class, DRAW);

            // A duplicated number would break gap detection for every client for the rest of the evening.
            assertThat(sequences).doesNotHaveDuplicates();
            assertThat(Set.copyOf(sequences)).hasSize(sequences.size());
        }
    }

    // ------------------------------------------------------------------ restart mid-ceremony

    @Nested
    @DisplayName("Backend restart mid-ceremony")
    class Restart {

        /**
         * Starts a second application against the same database, which is what the process coming back looks
         * like from the data's point of view: every in-memory structure is gone — the socket registry, the
         * sequence the old JVM had in its heap — while the schema, the allocations and the event log are not.
         *
         * A genuinely killed process is verified by hand during the ceremony rehearsal, because no automated
         * test can prove that a projector left running on a stage reconnects. What this covers is the part a
         * rehearsal cannot check reliably: that nothing about the ceremony lived only in memory.
         */
        @Test
        @DisplayName("A restarted backend resumes the same ceremony, with results and sequence intact")
        void restartResumesTheCeremony() {
            lockAndOpen();
            database.jdbc().update("UPDATE draw_participants SET attendance_status = 'READY'");

            List<Long> batchIds = database.jdbc().queryForList(
                    "SELECT id FROM batches ORDER BY batch_year", Long.class);

            // Two teams reveal before the crash.
            List<String> coloursBefore = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                String token = tokenFor(batchIds.get(i));
                coloursBefore.add(team("POST", "/api/team/" + token + "/reveal")
                        .path("colour").path("name").asText());
                team("POST", "/api/team/" + token + "/reveal/complete");
            }

            String commitmentBefore = admin("GET", "/api/admin/draws/" + DRAW, null)
                    .path("commitmentHash").asText();
            Long sequenceBefore = database.jdbc().queryForObject(
                    "SELECT live_event_sequence FROM draws WHERE draw_code = ?", Long.class, DRAW);
            assertThat(sequenceBefore).isGreaterThanOrEqualTo(6L); // lock, open, and two reveals of two events

            // --- the backend comes back ---
            try (ConfigurableApplicationContext restarted = new SpringApplicationBuilder(
                    RccJerseyDrawApplication.class)
                    .profiles("test")
                    // Command-line arguments, not .properties(): the latter land in defaultProperties, which
                    // application.properties outranks, so the second instance would try to bind 8080.
                    //
                    // Cleaning is off here regardless of what the test profile allows. A backend restart must
                    // never be capable of wiping a ceremony in progress.
                    .run("--server.port=0",
                            "--spring.flyway.clean-disabled=true",
                            "--spring.flyway.clean-on-validation-error=false")) {

                int newPort = Integer.parseInt(
                        restarted.getEnvironment().getRequiredProperty("local.server.port"));

                // A client reconnecting to the new process is told where the ceremony actually is, read from
                // the database rather than from anything the dead JVM was holding.
                try (LiveClient reconnected = LiveClient.connect(newPort, DRAW)) {
                    assertThat(reconnected.hello().path("currentSequence").asLong())
                            .isEqualTo(sequenceBefore);

                    // The two results already given out are unchanged, and still exactly as public as they were.
                    JsonNode live = exchange(newPort, "GET",
                            "/api/public/draws/" + DRAW + "/live", null, null);
                    assertThat(live.path("status").asText()).isEqualTo("LIVE");
                    assertThat(live.path("counts").path("revealed").asInt()).isEqualTo(2);
                    List<String> namesAfter = new ArrayList<>();
                    live.path("revealed").forEach(entry ->
                            namesAfter.add(entry.path("colour").path("name").asText()));
                    assertThat(namesAfter).containsExactlyInAnyOrderElementsOf(coloursBefore);

                    // The commitment is the same document, so the restart cannot be accused of a re-draw.
                    assertThat(exchange(newPort, "GET", "/api/admin/draws/" + DRAW, null, ADMIN_AUTH)
                            .path("commitmentHash").asText()).isEqualTo(commitmentBefore);

                    // The ceremony continues on the new process: the third team reveals, and its events carry
                    // the numbers that follow — no reset to 1, and no number reused.
                    String token = exchange(newPort, "POST", "/api/admin/draws/" + DRAW
                            + "/participants/" + batchIds.get(2) + "/issue-token", null, ADMIN_AUTH)
                            .path("token").asText();
                    exchange(newPort, "POST", "/api/team/" + token + "/reveal", null, null);
                    exchange(newPort, "POST", "/api/team/" + token + "/reveal/complete", null, null);

                    reconnected.awaitEvents(2, 10_000);
                    List<Long> sequencesAfter = reconnected.events().stream()
                            .map(event -> event.path("sequenceNumber").asLong())
                            .toList();
                    assertThat(sequencesAfter)
                            .containsExactly(sequenceBefore + 1, sequenceBefore + 2);

                    // And the whole log is still one strictly increasing run with no duplicates.
                    List<Long> logged = database.jdbc().queryForList("""
                            SELECT e.sequence_number FROM draw_events e
                            JOIN draws d ON d.id = e.draw_id
                            WHERE d.draw_code = ? ORDER BY e.sequence_number
                            """, Long.class, DRAW);
                    assertThat(logged).doesNotHaveDuplicates().isSorted();
                    assertThat(logged).hasSize((int) (sequenceBefore + 2));
                }
            }
        }
    }

    // ------------------------------------------------------------------ simultaneous reveals + load

    @Nested
    @DisplayName("Event-day load")
    class EventDay {

        @Test
        @DisplayName("Five teams revealing at once each get their own preallocated colour")
        void fiveSimultaneousReveals() throws Exception {
            assertSimultaneousReveals(5);
        }

        @Test
        @DisplayName("Ten teams revealing at once each get their own preallocated colour")
        void tenSimultaneousReveals() throws Exception {
            assertSimultaneousReveals(10);
        }

        @Test
        @DisplayName("Twenty connected sessions, twenty simultaneous reveals, one projector, one admin")
        void fullCeremonyLoad() throws Exception {
            lockAndOpen();
            database.jdbc().update("UPDATE draw_participants SET attendance_status = 'READY'");

            List<Long> batchIds = database.jdbc().queryForList(
                    "SELECT id FROM batches ORDER BY batch_year", Long.class);
            List<String> tokens = batchIds.stream().map(LiveEventIntegrationTest.this::tokenFor).toList();

            List<LiveClient> phones = new ArrayList<>();
            LiveClient projector = LiveClient.connect(port, DRAW);
            LiveClient adminScreen = LiveClient.connect(port, DRAW);
            try {
                // Twenty phones connect and identify themselves.
                for (int i = 0; i < 20; i++) {
                    LiveClient phone = LiveClient.connect(port, DRAW);
                    phone.identify(tokens.get(i));
                    phones.add(phone);
                }
                LiveClient.sleep(1500);

                assertThat(projector.isOpen()).isTrue();
                assertThat(adminScreen.isOpen()).isTrue();
                assertThat(phones).allMatch(LiveClient::isOpen);

                // All twenty reveal and complete at once.
                ExecutorService pool = Executors.newFixedThreadPool(20);
                CountDownLatch start = new CountDownLatch(1);
                AtomicInteger failures = new AtomicInteger();
                List<Future<String>> results = new ArrayList<>();

                long began = System.nanoTime();
                for (String token : tokens) {
                    results.add(pool.submit(() -> {
                        start.await(10, TimeUnit.SECONDS);
                        JsonNode revealed = team("POST", "/api/team/" + token + "/reveal");
                        if (revealed.path("_status").asInt() != 200) {
                            failures.incrementAndGet();
                            return null;
                        }
                        team("POST", "/api/team/" + token + "/reveal/complete");
                        return revealed.path("colour").path("name").asText();
                    }));
                }
                start.countDown();

                List<String> colours = new ArrayList<>();
                for (Future<String> result : results) {
                    String colour = result.get(90, TimeUnit.SECONDS);
                    if (colour != null) {
                        colours.add(colour);
                    }
                }
                pool.shutdownNow();
                long elapsedMs = (System.nanoTime() - began) / 1_000_000;

                // Every result unique, none lost, no REST errors.
                assertThat(failures.get()).isZero();
                assertThat(colours).hasSize(20).doesNotHaveDuplicates();

                // Both observers received every one of the forty reveal events.
                projector.awaitEvents(40, 30_000);
                adminScreen.awaitEvents(40, 30_000);

                List<String> projectorTypes = projector.eventTypes();
                assertThat(projectorTypes.stream()
                        .filter("TEAM_REVEAL_STARTED"::equals).count()).isEqualTo(20);
                assertThat(projectorTypes.stream()
                        .filter("TEAM_REVEALED"::equals).count()).isEqualTo(20);

                // Sequence numbers arrive strictly increasing, with no duplicates.
                List<Long> sequences = projector.events().stream()
                        .map(event -> event.path("sequenceNumber").asLong())
                        .toList();
                assertThat(sequences).doesNotHaveDuplicates();
                assertThat(sequences).isSorted();

                // The database agrees, and the draw can be completed.
                assertThat(database.countAllocations(DRAW)).isEqualTo(20);
                assertThat(database.jdbc().queryForObject(
                        "SELECT COUNT(*) FROM draw_participants WHERE reveal_status = 'REVEALED'",
                        Integer.class)).isEqualTo(20);

                System.out.printf("[load] 20 sessions, 20 reveals + completes in %d ms%n", elapsedMs);
            } finally {
                phones.forEach(LiveClient::close);
                projector.close();
                adminScreen.close();
            }
        }

        private void assertSimultaneousReveals(int teams) throws Exception {
            lockAndOpen();
            database.jdbc().update("UPDATE draw_participants SET attendance_status = 'READY'");

            List<Long> batchIds = database.jdbc().queryForList(
                    "SELECT TOP (" + teams + ") id FROM batches ORDER BY batch_year", Long.class);
            List<String> tokens = batchIds.stream().map(LiveEventIntegrationTest.this::tokenFor).toList();

            try (LiveClient projector = LiveClient.connect(port, DRAW)) {
                LiveClient.sleep(400);

                ExecutorService pool = Executors.newFixedThreadPool(teams);
                CountDownLatch start = new CountDownLatch(1);
                List<Future<String>> results = new ArrayList<>();

                List<String> completeFailures = new java.util.concurrent.CopyOnWriteArrayList<>();
                for (String token : tokens) {
                    results.add(pool.submit(() -> {
                        start.await(10, TimeUnit.SECONDS);
                        JsonNode revealed = team("POST", "/api/team/" + token + "/reveal");
                        JsonNode completed = team("POST", "/api/team/" + token + "/reveal/complete");
                        if (completed.path("_status").asInt() != 200) {
                            completeFailures.add(completed.toString());
                        }
                        return revealed.path("colour").path("name").asText();
                    }));
                }
                start.countDown();

                List<String> colours = new ArrayList<>();
                for (Future<String> result : results) {
                    colours.add(result.get(60, TimeUnit.SECONDS));
                }
                pool.shutdownNow();

                // Surfaced rather than ignored: a silently failed publish is exactly how the projector ends
                // up missing a reveal.
                assertThat(completeFailures).as("every completion must succeed").isEmpty();

                // Preallocated means preallocated: simultaneity cannot produce a collision.
                assertThat(colours).hasSize(teams).doesNotHaveDuplicates();

                projector.awaitEvents(teams * 2, 30_000);
                assertThat(projector.eventTypes().stream()
                        .filter("TEAM_REVEALED"::equals).count()).isEqualTo(teams);

                String revealedColours = projector.events().stream()
                        .filter(event -> "TEAM_REVEALED".equals(event.path("eventType").asText()))
                        .map(event -> event.path("payload").path("colour").path("name").asText())
                        .collect(Collectors.joining(","));
                assertThat(revealedColours.split(",")).doesNotHaveDuplicates();
            }
        }
    }
}
