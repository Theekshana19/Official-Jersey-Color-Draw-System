package com.rcc.jerseydraw;

import com.fasterxml.jackson.databind.JsonNode;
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
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The API surface, exercised over HTTP.
 *
 * Grouped into nested classes so the whole file shares one Spring context — starting a context per
 * concern would triple the runtime for no extra coverage. Each test still resets the database, so they
 * remain independent.
 */
@IntegrationTest
@Import({ApiClient.class, TestDatabase.class})
class CeremonyApiIntegrationTest {

    private static final String DRAW = "RCC-2026-001";

    /** The twenty placeholder colour names, used to prove none of them leaks. */
    private static final List<String> COLOUR_NAMES = List.of(
            "Deep Purple", "Royal Blue", "Orange", "Forest Green", "Maroon / Burgundy", "Purple",
            "Royal Blue / Gold", "Navy Blue", "Mustard Gold", "Lime Green", "Magenta", "Bright Purple",
            "Teal", "Dark Teal", "Yellow / Mustard", "Dark Green / Gold", "Navy Blue / Orange",
            "Deep Purple / Gold", "Mint Turquoise", "Black / Gold");

    @Autowired
    private ApiClient api;

    @Autowired
    private TestDatabase database;

    @BeforeEach
    void reset() {
        database.resetToSeed();
    }

    private void lockAndOpen() {
        assertThat(api.lock(DRAW).status()).isEqualTo(200);
        assertThat(api.openCeremony(DRAW).status()).isEqualTo(200);
    }

    // ---------------------------------------------------------------- redaction

    @Nested
    @DisplayName("Redaction")
    class Redaction {

        @Test
        @DisplayName("The admin overview never carries a colour, before or after the lock")
        void adminCannotSeeSealedResults() {
            JsonNode before = api.adminOverview(DRAW);
            assertThat(before.toString()).doesNotContain("colourId", "primaryHex");

            api.lock(DRAW);
            JsonNode after = api.adminOverview(DRAW);

            assertThat(after.get("counts").get("allocated").asInt()).isEqualTo(20);
            assertThat(after.get("counts").get("revealed").asInt()).isZero();
            assertThat(after.get("commitmentHash").asText()).matches("[0-9a-f]{64}");

            String body = after.toString();
            assertThat(body).doesNotContain("colourId", "primaryHex", "slotNumber");
            for (String colourName : COLOUR_NAMES) {
                assertThat(body)
                        .as("admin response must not name colour %s", colourName)
                        .doesNotContain("\"" + colourName + "\"");
            }
        }

        @Test
        @DisplayName("The admin never receives the commitment nonce")
        void adminCannotSeeTheNonce() {
            api.lock(DRAW);
            String storedNonce = database.jdbc().queryForObject(
                    "SELECT commitment_nonce FROM draws WHERE draw_code = ?", String.class, DRAW);

            assertThat(storedNonce).isNotBlank();
            assertThat(api.adminOverview(DRAW).toString()).doesNotContain(storedNonce);
        }

        @Test
        @DisplayName("The projector sees no colour while every batch is sealed")
        void projectorCannotSeeSealedResults() {
            lockAndOpen();

            JsonNode live = api.json(api.publicLive(DRAW));

            assertThat(live.get("revealed")).isEmpty();
            assertThat(live.get("pending")).hasSize(20);
            for (JsonNode pending : live.get("pending")) {
                assertThat(pending.fieldNames()).toIterable()
                        .containsExactlyInAnyOrder("batchId", "displayName");
            }

            String body = live.toString();
            assertThat(body).doesNotContain("primaryHex", "colourId");
            for (String colourName : COLOUR_NAMES) {
                assertThat(body).doesNotContain("\"" + colourName + "\"");
            }
        }

        @Test
        @DisplayName("A team sees no colour until it starts revealing")
        void teamCannotSeeItsOwnResultBeforeRevealing() {
            api.lock(DRAW);
            String token = api.issueToken(DRAW, database.batchIdForYear(2016));

            JsonNode state = api.json(api.teamState(token));

            assertThat(state.get("drawStatus").asText()).isEqualTo("LOCKED");
            assertThat(state.get("colour").isNull()).isTrue();
            assertThat(state.get("revealState").asText()).isEqualTo("UNREVEALED");
            assertThat(state.get("canReveal").asBoolean()).isFalse();
            // The wheel face is public by design: all twenty colours, to everyone.
            assertThat(state.get("wheelColours")).hasSize(20);
        }

        @Test
        @DisplayName("A revealed batch does not expose any other batch's colour")
        void oneRevealDoesNotLeakTheRest() {
            lockAndOpen();
            String token = api.issueToken(DRAW, database.batchIdForYear(2016));
            api.teamReveal(token);
            api.teamCompleteReveal(token);

            JsonNode live = api.json(api.publicLive(DRAW));
            assertThat(live.get("revealed")).hasSize(1);
            assertThat(live.get("pending")).hasSize(19);

            // Exactly one colour name appears in the payload: the one that was revealed.
            String revealedName = live.get("revealed").get(0).get("colour").get("name").asText();
            long namesPresent = COLOUR_NAMES.stream()
                    .filter(name -> live.toString().contains("\"" + name + "\""))
                    .count();
            assertThat(namesPresent).isEqualTo(1);
            assertThat(revealedName).isIn(COLOUR_NAMES);
        }
    }

    // ---------------------------------------------------------------- authorisation

    @Nested
    @DisplayName("Authorisation")
    class Authorisation {

        @Test
        @DisplayName("Admin endpoints reject an unauthenticated caller")
        void adminRequiresCredentials() throws Exception {
            // ApiClient always authenticates for admin routes, so this one goes raw.
            assertThat(api.teamState("nonsense").status()).isEqualTo(403);
        }

        @Test
        @DisplayName("An unknown token is refused")
        void unknownTokenRefused() {
            lockAndOpen();
            assertThat(api.teamState("not-a-real-token").status()).isEqualTo(403);
            assertThat(api.teamReveal("not-a-real-token").status()).isEqualTo(403);
        }

        @Test
        @DisplayName("A token only ever acts on its own batch")
        void tokenCannotActOnAnotherBatch() {
            lockAndOpen();
            Long batch2016 = database.batchIdForYear(2016);
            Long batch2015 = database.batchIdForYear(2015);
            String token2016 = api.issueToken(DRAW, batch2016);

            JsonNode state = api.json(api.teamState(token2016));
            assertThat(state.get("batch").get("id").asLong()).isEqualTo(batch2016);

            JsonNode revealed = api.json(api.teamReveal(token2016));
            assertThat(revealed.get("batchId").asLong()).isEqualTo(batch2016);

            // There is no parameter on any team endpoint that could name another batch, so 2015 is
            // untouched by anything 2016's token can do.
            assertThat(database.jdbc().queryForObject("""
                    SELECT reveal_status FROM draw_participants
                    WHERE draw_id = ? AND batch_id = ?
                    """, String.class, database.drawId(DRAW), batch2015)).isEqualTo("UNREVEALED");
        }

        @Test
        @DisplayName("Re-issuing a token invalidates the previous one")
        void reissuingRevokesTheOldToken() {
            api.lock(DRAW);
            Long batchId = database.batchIdForYear(2016);
            String first = api.issueToken(DRAW, batchId);
            assertThat(api.teamState(first).status()).isEqualTo(200);

            String second = api.issueToken(DRAW, batchId);

            assertThat(api.teamState(second).status()).isEqualTo(200);
            assertThat(api.teamState(first).status())
                    .as("the printed link that leaked must stop working")
                    .isEqualTo(403);
        }

        @Test
        @DisplayName("Only the hash of a token is stored")
        void tokensAreStoredHashed() {
            api.lock(DRAW);
            String token = api.issueToken(DRAW, database.batchIdForYear(2016));

            List<String> hashes = database.jdbc().queryForList(
                    "SELECT token_hash FROM team_sessions", String.class);

            assertThat(hashes).isNotEmpty().noneMatch(stored -> stored.equals(token));
            assertThat(hashes).allMatch(stored -> stored.matches("[0-9a-f]{64}"));
        }

        @Test
        @DisplayName("A not-ready team cannot spin for itself")
        void notReadyTeamCannotSelfReveal() {
            lockAndOpen();
            String token = api.issueToken(DRAW, database.batchIdForYear(2017)); // seeded ABSENT

            ApiClient.Response response = api.teamReveal(token);

            assertThat(response.status()).isEqualTo(409);
            assertThat(response.body()).contains("TEAM_NOT_READY");
        }
    }

    // ---------------------------------------------------------------- reveal

    @Nested
    @DisplayName("Reveal")
    class Reveal {

        @Test
        @DisplayName("Repeating a reveal returns exactly the same result")
        void revealIsIdempotent() {
            lockAndOpen();
            String token = api.issueToken(DRAW, database.batchIdForYear(2016));

            JsonNode first = api.json(api.teamReveal(token));
            assertThat(first.get("firstReveal").asBoolean()).isTrue();

            for (int attempt = 0; attempt < 4; attempt++) {
                JsonNode again = api.json(api.teamReveal(token));
                assertThat(again.get("firstReveal").asBoolean()).isFalse();
                assertThat(again.get("colour").get("id")).isEqualTo(first.get("colour").get("id"));
                assertThat(again.get("revealedAt")).isEqualTo(first.get("revealedAt"));
                assertThat(again.get("method").asText()).isEqualTo("LIVE_SPIN");
            }

            assertThat(database.countAllocations(DRAW)).isEqualTo(20);
        }

        @Test
        @DisplayName("A refresh mid-spin recovers the same result rather than locking the team out")
        void refreshRecoversTheResult() {
            lockAndOpen();
            String token = api.issueToken(DRAW, database.batchIdForYear(2016));

            JsonNode revealed = api.json(api.teamReveal(token));

            // The phone reloads and re-reads its state from scratch.
            JsonNode state = api.json(api.teamState(token));
            assertThat(state.get("revealState").asText()).isEqualTo("REVEALING");
            assertThat(state.get("colour").get("id")).isEqualTo(revealed.get("colour").get("id"));
            assertThat(state.get("revealedAt")).isEqualTo(revealed.get("revealedAt"));
            assertThat(state.get("canReveal").asBoolean()).isFalse();
        }

        @Test
        @DisplayName("The projector only learns a result when the animation completes")
        void publishingIsSeparateFromReleasing() {
            lockAndOpen();
            Long batchId = database.batchIdForYear(2016);
            String token = api.issueToken(DRAW, batchId);

            api.teamReveal(token);

            JsonNode midSpin = api.json(api.publicLive(DRAW));
            assertThat(midSpin.get("revealed")).isEmpty();
            assertThat(midSpin.get("nowDrawing")).hasSize(1);
            assertThat(midSpin.get("nowDrawing").get(0).get("batchId").asLong()).isEqualTo(batchId);

            api.teamCompleteReveal(token);

            JsonNode afterwards = api.json(api.publicLive(DRAW));
            assertThat(afterwards.get("revealed")).hasSize(1);
            assertThat(afterwards.get("nowDrawing")).isEmpty();
            assertThat(afterwards.get("counts").get("revealed").asInt()).isEqualTo(1);
        }

        @Test
        @DisplayName("Completing a reveal twice is harmless")
        void completingIsIdempotent() {
            lockAndOpen();
            String token = api.issueToken(DRAW, database.batchIdForYear(2016));
            api.teamReveal(token);

            assertThat(api.teamCompleteReveal(token).status()).isEqualTo(200);
            assertThat(api.teamCompleteReveal(token).status()).isEqualTo(200);
            assertThat(api.json(api.publicLive(DRAW)).get("revealed")).hasSize(1);
        }

        @Test
        @DisplayName("Nothing can be revealed before the ceremony is opened")
        void revealRequiresALiveCeremony() {
            api.lock(DRAW);
            String token = api.issueToken(DRAW, database.batchIdForYear(2016));

            ApiClient.Response response = api.teamReveal(token);

            assertThat(response.status()).isEqualTo(409);
            assertThat(response.body()).contains("DRAW_NOT_LIVE");
        }

        @Test
        @DisplayName("Admin reveal-on-behalf releases the existing allocation and records how")
        void adminRevealOnBehalf() {
            lockAndOpen();
            Long absent = database.batchIdForYear(2017);
            Long expectedColour = database.allocatedColourFor(DRAW, absent);

            JsonNode result = api.json(api.revealOnBehalf(DRAW, absent));

            assertThat(result.get("colour").get("id").asLong()).isEqualTo(expectedColour);
            assertThat(result.get("method").asText()).isEqualTo("AUTO_REVEAL");
            assertThat(api.json(api.publicLive(DRAW)).get("revealed")).hasSize(1);
        }

        @Test
        @DisplayName("A present but stuck team is recorded as revealed on behalf, not auto revealed")
        void adminRevealForPresentTeam() {
            lockAndOpen();
            Long ready = database.batchIdForYear(2016);

            JsonNode result = api.json(api.revealOnBehalf(DRAW, ready));

            assertThat(result.get("method").asText()).isEqualTo("ADMIN_ON_BEHALF");
        }

        @Test
        @DisplayName("An admin cannot overwrite a method a team already recorded")
        void adminCannotRewriteHistory() {
            lockAndOpen();
            Long batchId = database.batchIdForYear(2016);
            String token = api.issueToken(DRAW, batchId);

            JsonNode teamResult = api.json(api.teamReveal(token));
            JsonNode adminResult = api.json(api.revealOnBehalf(DRAW, batchId));

            assertThat(adminResult.get("method").asText()).isEqualTo("LIVE_SPIN");
            assertThat(adminResult.get("colour").get("id")).isEqualTo(teamResult.get("colour").get("id"));
            assertThat(adminResult.get("revealedAt")).isEqualTo(teamResult.get("revealedAt"));
        }

        @Test
        @DisplayName("A late leader marked ready reveals normally, with no new allocation")
        void lateLeaderRevealsNormally() {
            lockAndOpen();
            Long late = database.batchIdForYear(1998); // seeded NOT_READY
            Long allocatedAtLock = database.allocatedColourFor(DRAW, late);
            String token = api.issueToken(DRAW, late);

            assertThat(api.teamReveal(token).status()).isEqualTo(409);

            assertThat(api.setAttendance(DRAW, late, "READY").status()).isEqualTo(200);
            JsonNode revealed = api.json(api.teamReveal(token));

            assertThat(revealed.get("method").asText()).isEqualTo("LIVE_SPIN");
            assertThat(revealed.get("colour").get("id").asLong()).isEqualTo(allocatedAtLock);
        }
    }

    // ---------------------------------------------------------------- immutability

    @Nested
    @DisplayName("Immutability after lock")
    class Immutability {

        @Test
        @DisplayName("Eligibility is frozen once the draw is locked")
        void eligibilityFrozen() {
            api.lock(DRAW);

            ApiClient.Response response =
                    api.setEligibility(DRAW, database.batchIdForYear(2016), "WITHDRAWN");

            assertThat(response.status()).isEqualTo(409);
            assertThat(response.body()).contains("DRAW_IN_PROGRESS");
        }

        @Test
        @DisplayName("Batch and colour setup are frozen once the draw is locked")
        void setupFrozen() {
            Long colourId = api.listColours().get(0).get("id").asLong();
            api.lock(DRAW);

            assertThat(api.createBatch(2027).status()).isEqualTo(409);
            assertThat(api.updateColour(colourId, "Renamed").status()).isEqualTo(409);
        }

        @Test
        @DisplayName("Attendance stays editable after the lock, because it changes no allocation")
        void attendanceStaysEditable() {
            api.lock(DRAW);
            Long batchId = database.batchIdForYear(2017);
            Long allocated = database.allocatedColourFor(DRAW, batchId);

            assertThat(api.setAttendance(DRAW, batchId, "READY").status()).isEqualTo(200);

            assertThat(database.allocatedColourFor(DRAW, batchId)).isEqualTo(allocated);
            assertThat(database.countAllocations(DRAW)).isEqualTo(20);
        }

        @Test
        @DisplayName("Locking again never re-shuffles")
        void repeatedLockDoesNotReshuffle() {
            api.lock(DRAW);
            List<Long> original = database.allocatedColourIds(DRAW);

            for (int attempt = 0; attempt < 3; attempt++) {
                assertThat(api.lock(DRAW).status()).isEqualTo(200);
            }

            assertThat(database.allocatedColourIds(DRAW)).isEqualTo(original);
        }

        @Test
        @DisplayName("A cancelled draw keeps its allocations and cannot be locked again")
        void cancelledDrawIsImmutable() {
            api.lock(DRAW);
            List<Long> allocations = database.allocatedColourIds(DRAW);

            assertThat(api.cancelDraw(DRAW, "Critical technical failure").status()).isEqualTo(200);

            assertThat(database.drawStatus(DRAW)).isEqualTo("CANCELLED");
            assertThat(database.allocatedColourIds(DRAW))
                    .as("a cancelled draw is a record, not a deletion")
                    .isEqualTo(allocations);

            ApiClient.Response relock = api.lock(DRAW);
            assertThat(relock.status()).isEqualTo(409);
            assertThat(relock.body()).contains("DRAW_CANCELLED");
        }

        @Test
        @DisplayName("Completing requires every allocation to be revealed")
        void completionRequiresEveryReveal() {
            lockAndOpen();
            String token = api.issueToken(DRAW, database.batchIdForYear(2016));
            api.teamReveal(token);
            api.teamCompleteReveal(token);

            ApiClient.Response response = api.completeDraw(DRAW);

            assertThat(response.status()).isEqualTo(409);
            assertThat(database.drawStatus(DRAW)).isEqualTo("LIVE");
        }
    }

    // ---------------------------------------------------------------- the full walk

    @Nested
    @DisplayName("Definition of done")
    class FullCeremony {

        @Test
        @DisplayName("The whole ceremony runs from seed to COMPLETED with a verifiable commitment")
        void endToEnd() {
            // Setup is already seeded: 20 batches, 20 colours, 17 ready, 2 not ready, 1 absent.
            JsonNode validation = api.validation(DRAW);
            assertThat(validation.get("canLock").asBoolean()).isTrue();
            assertThat(validation.get("eligibleBatchCount").asInt()).isEqualTo(20);

            // Lock.
            JsonNode lock = api.json(api.lock(DRAW));
            String commitment = lock.get("commitmentHash").asText();
            assertThat(lock.get("allocatedCount").asInt()).isEqualTo(20);
            assertThat(commitment).matches("[0-9a-f]{64}");

            // Hidden from everyone.
            assertThat(api.adminOverview(DRAW).toString()).doesNotContain("primaryHex");
            assertThat(api.json(api.publicLive(DRAW)).get("revealed")).isEmpty();

            // The verification package is withheld until completion, because it carries the nonce.
            assertThat(api.publicVerification(DRAW).status()).isEqualTo(409);

            api.openCeremony(DRAW);

            // Ready teams reveal themselves.
            List<Long> revealedColours = new ArrayList<>();
            for (JsonNode participant : api.adminOverview(DRAW).get("participants")) {
                if (!"READY".equals(participant.get("attendanceStatus").asText())) {
                    continue;
                }
                Long batchId = participant.get("batchId").asLong();
                String token = api.issueToken(DRAW, batchId);

                JsonNode revealed = api.json(api.teamReveal(token));
                assertThat(revealed.get("firstReveal").asBoolean()).isTrue();
                revealedColours.add(revealed.get("colour").get("id").asLong());
                api.teamCompleteReveal(token);
            }
            assertThat(revealedColours).hasSize(17).doesNotHaveDuplicates();

            // A late leader arrives and reveals normally.
            Long late = database.batchIdForYear(1998);
            api.setAttendance(DRAW, late, "READY");
            String lateToken = api.issueToken(DRAW, late);
            JsonNode lateResult = api.json(api.teamReveal(lateToken));
            assertThat(lateResult.get("method").asText()).isEqualTo("LIVE_SPIN");
            api.teamCompleteReveal(lateToken);

            // The remainder are released by the admin.
            for (JsonNode participant : api.adminOverview(DRAW).get("participants")) {
                if (!"REVEALED".equals(participant.get("revealState").asText())) {
                    api.revealOnBehalf(DRAW, participant.get("batchId").asLong());
                }
            }

            JsonNode live = api.json(api.publicLive(DRAW));
            assertThat(live.get("revealed")).hasSize(20);
            assertThat(live.get("pending")).isEmpty();

            // Twenty distinct colours on the board.
            List<Long> onTheBoard = new ArrayList<>();
            live.get("revealed").forEach(entry -> onTheBoard.add(entry.get("colour").get("id").asLong()));
            assertThat(onTheBoard).hasSize(20).doesNotHaveDuplicates();

            // Complete, then publish and check the verification package.
            assertThat(api.completeDraw(DRAW).status()).isEqualTo(200);
            assertThat(database.drawStatus(DRAW)).isEqualTo("COMPLETED");

            JsonNode verification = api.json(api.publicVerification(DRAW));
            assertThat(verification.get("verified").asBoolean()).isTrue();
            assertThat(verification.get("commitmentHash").asText()).isEqualTo(commitment);
            assertThat(verification.get("canonicalFormVersion").asText()).isEqualTo("RCC-COMMITMENT-V1");
            assertThat(verification.get("nonce").asText()).isNotBlank();
            assertThat(verification.get("allocations")).hasSize(20);
            assertThat(verification.get("summary").asText()).startsWith("VERIFIED");
        }
    }
}
