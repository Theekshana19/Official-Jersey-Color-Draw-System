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
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The rule the whole feature rests on:
 *
 * <pre>
 *     draw result  →  jersey number N  →  name  →  /jerseys/jersey-NN.jpeg
 * </pre>
 *
 * all read from <strong>one</strong> row. A ceremony that announces "Teal" while showing the navy sheet
 * would be worse than a broken page: the room would see the committee contradict itself on the projector.
 *
 * So these tests do not check that the mapping exists — they check that it is impossible for the number,
 * the name and the artwork to come from different places. Every assertion follows a value out of the
 * database and through the API a real surface reads, and the artwork path is always compared against the
 * number in the same payload rather than against a list held here.
 */
@IntegrationTest
@Import({ApiClient.class, TestDatabase.class})
class JerseyArtworkMappingTest {

    private static final String DRAW = "RCC-2026-001";

    /** The approved audit: design number to display name, from the twenty supplied sheets. */
    private static final Map<Integer, String> OFFICIAL_DESIGNS = Map.ofEntries(
            Map.entry(1, "Deep Purple"),
            Map.entry(2, "Royal Blue"),
            Map.entry(3, "Orange"),
            Map.entry(4, "Forest Green"),
            Map.entry(5, "Maroon / Burgundy"),
            Map.entry(6, "Purple"),
            Map.entry(7, "Royal Blue / Gold"),
            Map.entry(8, "Navy Blue"),
            Map.entry(9, "Mustard Gold"),
            Map.entry(10, "Lime Green"),
            Map.entry(11, "Magenta"),
            Map.entry(12, "Bright Purple"),
            Map.entry(13, "Teal"),
            Map.entry(14, "Dark Teal"),
            Map.entry(15, "Yellow / Mustard"),
            Map.entry(16, "Dark Green / Gold"),
            Map.entry(17, "Navy Blue / Orange"),
            Map.entry(18, "Deep Purple / Gold"),
            Map.entry(19, "Mint Turquoise"),
            Map.entry(20, "Black / Gold"));

    /** The names that are gone. Their presence would mean the re-key silently did not apply. */
    private static final List<String> RETIRED_PLACEHOLDERS = List.of(
            "Emerald Green", "Sky Blue", "Pink", "Gold", "Turquoise", "Burgundy",
            "Violet", "Black", "Silver", "Coral", "White", "Red");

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

    /** The artwork path a given design number must have, derived rather than looked up. */
    private static String expectedArtwork(int number) {
        return String.format("/jerseys/jersey-%02d.jpeg", number);
    }

    // ------------------------------------------------------------------ the records

    @Nested
    @DisplayName("Colour records")
    class Records {

        @Test
        @DisplayName("Exactly twenty active designs, numbered 1-20 with no gaps or repeats")
        void twentyUniqueDesigns() {
            List<Integer> slots = database.jdbc().queryForList(
                    "SELECT slot_number FROM jersey_colours WHERE active = 1 ORDER BY slot_number",
                    Integer.class);

            assertThat(slots).hasSize(20).doesNotHaveDuplicates();
            assertThat(slots).containsExactlyElementsOf(
                    java.util.stream.IntStream.rangeClosed(1, 20).boxed().toList());
        }

        @Test
        @DisplayName("Every record's artwork URL matches its own number, and no two share a file")
        void artworkFollowsTheNumber() {
            List<Map<String, Object>> rows = database.jdbc().queryForList(
                    "SELECT slot_number, front_artwork_url, back_artwork_url FROM jersey_colours ORDER BY slot_number");

            List<String> urls = new ArrayList<>();
            for (Map<String, Object> row : rows) {
                int number = (int) row.get("slot_number");
                String url = (String) row.get("front_artwork_url");

                assertThat(url)
                        .as("design %d must carry its own artwork", number)
                        .isEqualTo(expectedArtwork(number));
                // The supplied file is one sheet holding both faces, so a separate back is wrong by design.
                assertThat(row.get("back_artwork_url"))
                        .as("design %d must not claim a separate back image", number)
                        .isNull();
                urls.add(url);
            }
            assertThat(urls).hasSize(20).doesNotHaveDuplicates();
        }

        @Test
        @DisplayName("Names match the approved audit, and the placeholder names are gone")
        void namesMatchTheAudit() {
            List<Map<String, Object>> rows = database.jdbc().queryForList(
                    "SELECT slot_number, name, primary_hex, accent_hex FROM jersey_colours ORDER BY slot_number");

            for (Map<String, Object> row : rows) {
                int number = (int) row.get("slot_number");
                assertThat((String) row.get("name"))
                        .as("design %d name", number)
                        .isEqualTo(OFFICIAL_DESIGNS.get(number));
                // Base and accent both present: the accent is what keeps a wheel segment's number legible.
                assertThat((String) row.get("primary_hex")).matches("#[0-9A-Fa-f]{6}");
                assertThat((String) row.get("accent_hex")).matches("#[0-9A-Fa-f]{6}");
            }

            List<String> names = database.jdbc().queryForList(
                    "SELECT name FROM jersey_colours", String.class);
            assertThat(names).doesNotContainAnyElementsOf(RETIRED_PLACEHOLDERS);
        }

        @Test
        @DisplayName("The admin colour list serves the same record the database holds")
        void adminListMatchesTheDatabase() {
            JsonNode colours = api.listColours();

            assertThat(colours).hasSize(20);
            for (JsonNode colour : colours) {
                int number = colour.path("colourNumber").asInt();
                assertThat(colour.path("name").asText()).isEqualTo(OFFICIAL_DESIGNS.get(number));
                assertThat(colour.path("frontImageUrl").asText()).isEqualTo(expectedArtwork(number));
                assertThat(colour.path("backImageUrl").isNull()).isTrue();
            }
        }
    }

    // ------------------------------------------------------------------ the draw

    @Nested
    @DisplayName("Draw results")
    class Results {

        /**
         * The invariant, over a whole ceremony.
         *
         * Every batch is revealed and each result is checked as a unit: whatever number came back, the name
         * and the artwork in that same payload must belong to it. Because all twenty designs are allocated,
         * this covers every one of them — including the pairs that look alike as flat colours, 04/16 green,
         * 08/17 navy, 09/15 yellow and 13/14 teal, which is exactly where a stale second mapping would show
         * itself.
         */
        @Test
        @DisplayName("Every revealed result keeps number, name and artwork from one record")
        void resultsAreSelfConsistent() {
            api.lock(DRAW);
            api.openCeremony(DRAW);

            List<Long> batchIds = database.jdbc().queryForList(
                    "SELECT batch_id FROM draw_allocations WHERE draw_id = ?", Long.class,
                    database.drawId(DRAW));
            assertThat(batchIds).hasSize(20);

            List<Integer> numbersSeen = new ArrayList<>();
            for (Long batchId : batchIds) {
                JsonNode result = api.revealOnBehalf(DRAW, batchId).json(objectMapper);
                JsonNode colour = result.path("colour");

                int number = colour.path("colourNumber").asInt();
                assertThat(number).isBetween(1, 20);
                assertThat(colour.path("name").asText())
                        .as("name for design %d", number)
                        .isEqualTo(OFFICIAL_DESIGNS.get(number));
                assertThat(colour.path("frontImageUrl").asText())
                        .as("artwork for design %d", number)
                        .isEqualTo(expectedArtwork(number));
                numbersSeen.add(number);
            }

            // All twenty designs, each exactly once: the invariant was checked against every one.
            assertThat(numbersSeen).hasSize(20).doesNotHaveDuplicates();
        }

        @Test
        @DisplayName("The team's own view carries the same record as the admin reveal")
        void teamViewMatches() {
            api.lock(DRAW);
            api.openCeremony(DRAW);
            Long batchId = database.batchIdForYear(2016);
            String token = api.issueToken(DRAW, batchId);

            JsonNode revealed = api.teamReveal(token).json(objectMapper).path("colour");
            api.teamCompleteReveal(token);
            JsonNode onPhone = api.teamState(token).json(objectMapper).path("colour");

            int number = revealed.path("colourNumber").asInt();
            assertThat(onPhone.path("colourNumber").asInt()).isEqualTo(number);
            assertThat(onPhone.path("name").asText()).isEqualTo(OFFICIAL_DESIGNS.get(number));
            assertThat(onPhone.path("frontImageUrl").asText()).isEqualTo(expectedArtwork(number));
        }

        @Test
        @DisplayName("The projector feed carries the same record, artwork included")
        void projectorMatches() {
            api.lock(DRAW);
            api.openCeremony(DRAW);
            Long batchId = database.batchIdForYear(2016);
            JsonNode revealed = api.revealOnBehalf(DRAW, batchId).json(objectMapper).path("colour");

            JsonNode live = api.publicLive(DRAW).json(objectMapper);
            JsonNode onProjector = live.path("revealed").get(0).path("colour");

            assertThat(onProjector.path("colourNumber").asInt())
                    .isEqualTo(revealed.path("colourNumber").asInt());
            assertThat(onProjector.path("name").asText()).isEqualTo(revealed.path("name").asText());
            assertThat(onProjector.path("frontImageUrl").asText())
                    .isEqualTo(expectedArtwork(revealed.path("colourNumber").asInt()));
        }

        @Test
        @DisplayName("The wheel face a phone receives is the twenty official designs with their artwork")
        void wheelFaceIsOfficial() {
            api.lock(DRAW);
            api.openCeremony(DRAW);
            String token = api.issueToken(DRAW, database.batchIdForYear(2016));

            JsonNode wheel = api.teamState(token).json(objectMapper).path("wheelColours");

            assertThat(wheel).hasSize(20);
            for (JsonNode colour : wheel) {
                int number = colour.path("colourNumber").asInt();
                assertThat(colour.path("name").asText()).isEqualTo(OFFICIAL_DESIGNS.get(number));
                assertThat(colour.path("frontImageUrl").asText()).isEqualTo(expectedArtwork(number));
            }
        }

        @Test
        @DisplayName("A replayed reveal returns the identical record, so a refresh cannot change the jersey")
        void replayIsStable() {
            api.lock(DRAW);
            api.openCeremony(DRAW);
            String token = api.issueToken(DRAW, database.batchIdForYear(2016));

            JsonNode first = api.teamReveal(token).json(objectMapper);
            JsonNode again = api.teamReveal(token).json(objectMapper);

            assertThat(again.path("firstReveal").asBoolean()).isFalse();
            assertThat(again.path("colour").path("colourNumber").asInt())
                    .isEqualTo(first.path("colour").path("colourNumber").asInt());
            assertThat(again.path("colour").path("frontImageUrl").asText())
                    .isEqualTo(first.path("colour").path("frontImageUrl").asText());
        }
    }
}
