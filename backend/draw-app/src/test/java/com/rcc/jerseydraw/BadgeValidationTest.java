package com.rcc.jerseydraw;

import com.fasterxml.jackson.databind.JsonNode;
import com.rcc.jerseydraw.support.ApiClient;
import com.rcc.jerseydraw.support.IntegrationTest;
import com.rcc.jerseydraw.support.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Proves V-3 is a real rule, not a comment.
 *
 * The rest of the suite runs with badge enforcement off, because the artwork does not exist yet and every
 * ceremony test needs to reach a lock. That is exactly the situation in which a rule quietly rots — so
 * this class turns enforcement on and checks that a draw with missing badges is genuinely refused.
 *
 * Runs in its own Spring context because the setting is read at construction time.
 */
@IntegrationTest
@Import({ApiClient.class, TestDatabase.class})
@TestPropertySource(properties = "rcc.validation.require-badge-artwork=true")
class BadgeValidationTest {

    private static final String DRAW = "RCC-2026-001";

    @Autowired
    private ApiClient api;

    @Autowired
    private TestDatabase database;

    @BeforeEach
    void reset() {
        database.resetToSeed();
    }

    @Test
    @DisplayName("With enforcement on, missing badges fail V-3 and block the lock")
    void missingBadgesBlockTheLock() {
        JsonNode validation = api.validation(DRAW);

        JsonNode badgeRule = ruleById(validation, "V-3");
        assertThat(badgeRule.get("passed").asBoolean()).isFalse();
        assertThat(badgeRule.get("detail").asText()).contains("20 without a badge", "official lock");
        assertThat(validation.get("canLock").asBoolean()).isFalse();

        ApiClient.Response lock = api.lock(DRAW);
        assertThat(lock.status()).isEqualTo(409);
        assertThat(lock.body()).contains("VALIDATION_FAILED", "V-3");
        assertThat(database.countAllocations(DRAW)).isZero();
    }

    @Test
    @DisplayName("With badges supplied, V-3 passes and the draw locks")
    void suppliedBadgesSatisfyTheRule() {
        database.jdbc().update("UPDATE batches SET badge_url = CONCAT('/media/badge/', batch_year, '.png')");

        JsonNode validation = api.validation(DRAW);
        assertThat(ruleById(validation, "V-3").get("passed").asBoolean()).isTrue();
        assertThat(ruleById(validation, "V-3").get("detail").asText()).isEqualTo("all present");
        assertThat(validation.get("canLock").asBoolean()).isTrue();

        assertThat(api.lock(DRAW).status()).isEqualTo(200);
        assertThat(database.countAllocations(DRAW)).isEqualTo(20);
    }

    @Test
    @DisplayName("A single batch without a badge is enough to refuse an official lock")
    void oneMissingBadgeIsEnough() {
        database.jdbc().update("UPDATE batches SET badge_url = CONCAT('/media/badge/', batch_year, '.png')");
        database.jdbc().update("UPDATE batches SET badge_url = NULL WHERE batch_year = 2016");

        assertThat(api.validation(DRAW).get("canLock").asBoolean()).isFalse();
        assertThat(ruleById(api.validation(DRAW), "V-3").get("detail").asText())
                .contains("1 without a badge");
        assertThat(api.lock(DRAW).status()).isEqualTo(409);
    }

    @Test
    @DisplayName("A withdrawn batch without a badge does not block the draw")
    void onlyEligibleBatchesNeedBadges() {
        database.jdbc().update("UPDATE batches SET badge_url = CONCAT('/media/badge/', batch_year, '.png')");
        database.jdbc().update("UPDATE batches SET badge_url = NULL WHERE batch_year = 1995");
        database.setEligibility(1995, "WITHDRAWN");

        assertThat(api.validation(DRAW).get("canLock").asBoolean()).isTrue();
        assertThat(api.lock(DRAW).status()).isEqualTo(200);
        assertThat(database.countAllocations(DRAW)).isEqualTo(19);
    }

    private static JsonNode ruleById(JsonNode validation, String id) {
        for (JsonNode rule : validation.get("rules")) {
            if (id.equals(rule.get("id").asText())) {
                return rule;
            }
        }
        throw new AssertionError("No rule " + id + " in " + validation);
    }
}
