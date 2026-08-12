package com.rcc.jerseydraw;

import com.fasterxml.jackson.databind.JsonNode;
import com.rcc.draw.verification.CommitmentDocument;
import com.rcc.draw.verification.CommitmentService;
import com.rcc.jerseydraw.support.ApiClient;
import com.rcc.jerseydraw.support.IntegrationTest;
import com.rcc.jerseydraw.support.TestDatabase;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Proves the published commitment survives being written to SQL Server and read back — which is what
 * makes it verifiable after a restart, days later, by someone who was not in the room.
 *
 * The risk being tested is narrow and easy to get wrong: the canonical document hashes {@code locked_at}
 * at millisecond precision. Store it in a column with more precision, or read it back through a type
 * that renders it differently, and the recomputed hash silently stops matching the one that was on the
 * projector. Nothing would fail at lock time; the draw would simply become unverifiable.
 */
@IntegrationTest
@Import({ApiClient.class, TestDatabase.class})
class CommitmentPersistenceTest {

    private static final String DRAW = "RCC-2026-001";

    @Autowired
    private ApiClient api;

    @Autowired
    private TestDatabase database;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Autowired
    private CommitmentService commitmentService;

    @BeforeEach
    void reset() {
        database.resetToSeed();
    }

    @Test
    @DisplayName("locked_at is stored at exactly millisecond precision")
    void lockedAtKeepsMillisecondPrecision() {
        JsonNode lock = api.json(api.lock(DRAW));

        Timestamp stored = database.jdbc().queryForObject(
                "SELECT locked_at FROM draws WHERE draw_code = ?", Timestamp.class, DRAW);

        assertThat(stored).isNotNull();
        assertThat(stored.getNanos() % 1_000_000)
                .as("sub-millisecond digits would break the commitment round trip")
                .isZero();

        Instant fromApi = Instant.parse(lock.get("lockedAt").asText());
        assertThat(fromApi.getNano() % 1_000_000).isZero();
    }

    @Test
    @DisplayName("The commitment recomputes from rows read back out of SQL Server")
    void commitmentRecomputesFromPersistedRows() throws Exception {
        String publishedHash = api.json(api.lock(DRAW)).get("commitmentHash").asText();
        completeWholeCeremony();

        // Read every committed fact back from the database, with a completely fresh EntityManager so
        // nothing is served from an in-memory cache, then rebuild the document by hand and hash it.
        CommitmentDocument rebuilt = rebuildFromDatabaseDirectly();

        assertThat(commitmentService.commit(rebuilt).hashHex()).isEqualTo(publishedHash);
    }

    @Test
    @DisplayName("The published verification package verifies, and reports VERIFIED")
    void verificationPackageVerifies() {
        String publishedHash = api.json(api.lock(DRAW)).get("commitmentHash").asText();
        completeWholeCeremony();

        JsonNode verification = api.json(api.publicVerification(DRAW));

        assertThat(verification.get("verified").asBoolean()).isTrue();
        assertThat(verification.get("summary").asText()).startsWith("VERIFIED");
        assertThat(verification.get("commitmentHash").asText()).isEqualTo(publishedHash);
        assertThat(verification.get("canonicalForm").asText())
                .startsWith("RCC-COMMITMENT-V1\ndrawId=" + DRAW);
        assertThat(verification.get("allocations")).hasSize(20);
        assertThat(verification.get("batches")).hasSize(20);
        assertThat(verification.get("colours")).hasSize(20);
    }

    @Test
    @DisplayName("The canonical form the API publishes hashes to the stored commitment")
    void publishedCanonicalFormIsTheOneThatWasHashed() throws Exception {
        api.lock(DRAW);
        completeWholeCeremony();

        JsonNode verification = api.json(api.publicVerification(DRAW));
        String canonicalForm = verification.get("canonicalForm").asText();

        // Hash the exact bytes the API handed out, the way an outside verifier would.
        assertThat(com.rcc.draw.verification.CommitmentService.class).isNotNull();
        String recomputed = sha256Hex(canonicalForm);

        assertThat(recomputed).isEqualTo(database.commitmentHash(DRAW));
    }

    @Test
    @DisplayName("Data survives a fresh persistence context reading straight from SQL Server")
    void stateSurvivesAFreshContext() {
        api.lock(DRAW);
        List<Long> allocationsBefore = database.allocatedColourIds(DRAW);
        String hashBefore = database.commitmentHash(DRAW);
        completeWholeCeremony();

        // A brand new EntityManager shares no state with the one the requests used; everything below
        // comes off disk.
        EntityManager fresh = entityManagerFactory.createEntityManager();
        try {
            Object[] row = (Object[]) fresh.createNativeQuery("""
                    SELECT status, commitment_hash, algorithm_version FROM draws WHERE draw_code = ?1
                    """).setParameter(1, DRAW).getSingleResult();

            assertThat(row[0]).isEqualTo("COMPLETED");
            assertThat(row[1]).isEqualTo(hashBefore);
            assertThat(row[2]).isEqualTo("RCC_SECURE_SHUFFLE_V1");
        } finally {
            fresh.close();
        }

        assertThat(database.allocatedColourIds(DRAW)).isEqualTo(allocationsBefore);
        assertThat(database.countAllocations(DRAW)).isEqualTo(20);
    }

    @Test
    @DisplayName("The nonce is withheld until the draw completes, then published")
    void nonceIsWithheldUntilCompletion() {
        api.lock(DRAW);
        String storedNonce = database.jdbc().queryForObject(
                "SELECT commitment_nonce FROM draws WHERE draw_code = ?", String.class, DRAW);
        assertThat(storedNonce).isNotBlank().hasSize(43);

        // Locked, live: no surface exposes it.
        assertThat(api.adminOverview(DRAW).toString()).doesNotContain(storedNonce);
        assertThat(api.publicLive(DRAW).body()).doesNotContain(storedNonce);
        assertThat(api.publicVerification(DRAW).status()).isEqualTo(409);

        api.openCeremony(DRAW);
        assertThat(api.publicLive(DRAW).body()).doesNotContain(storedNonce);
        assertThat(api.publicVerification(DRAW).status()).isEqualTo(409);

        revealEverything();
        api.completeDraw(DRAW);

        // Completed: now it is published, because it can no longer hide anything.
        JsonNode verification = api.json(api.publicVerification(DRAW));
        assertThat(verification.get("nonce").asText()).isEqualTo(storedNonce);
    }

    // --- helpers ---

    private void completeWholeCeremony() {
        api.openCeremony(DRAW);
        revealEverything();
        assertThat(api.completeDraw(DRAW).status()).isEqualTo(200);
    }

    private void revealEverything() {
        for (JsonNode participant : api.adminOverview(DRAW).get("participants")) {
            if (!"REVEALED".equals(participant.get("revealState").asText())) {
                api.revealOnBehalf(DRAW, participant.get("batchId").asLong());
            }
        }
    }

    /**
     * Rebuilds the commitment document from raw SQL, independent of the query service, so a bug in the
     * production read path cannot make this test agree with it by accident.
     */
    private CommitmentDocument rebuildFromDatabaseDirectly() {
        Long eventId = database.jdbc().queryForObject(
                "SELECT event_id FROM draws WHERE draw_code = ?", Long.class, DRAW);
        // Read as a LocalDateTime and pin it to UTC. A plain java.sql.Timestamp would be interpreted in
        // the JVM's default zone, shifting the instant and producing a different hash — which is exactly
        // the failure mode this test class exists to catch, so the test must not reproduce it itself.
        Instant lockedAt = database.jdbc().queryForObject(
                        "SELECT locked_at FROM draws WHERE draw_code = ?",
                        java.time.LocalDateTime.class, DRAW)
                .toInstant(java.time.ZoneOffset.UTC);
        String algorithm = database.jdbc().queryForObject(
                "SELECT algorithm_version FROM draws WHERE draw_code = ?", String.class, DRAW);
        String nonce = database.jdbc().queryForObject(
                "SELECT commitment_nonce FROM draws WHERE draw_code = ?", String.class, DRAW);

        List<Long> batchIds = database.jdbc().queryForList("""
                SELECT p.batch_id FROM draw_participants p
                JOIN draws d ON d.id = p.draw_id
                WHERE d.draw_code = ? AND p.included_in_allocation = 1
                ORDER BY p.batch_id
                """, Long.class, DRAW);
        List<Long> colourIds = database.jdbc().queryForList("""
                SELECT c.id FROM jersey_colours c WHERE c.active = 1 ORDER BY c.id
                """, Long.class);

        List<com.rcc.draw.draw.domain.allocation.Allocation> allocations = database.jdbc().query("""
                SELECT a.batch_id, a.colour_id FROM draw_allocations a
                JOIN draws d ON d.id = a.draw_id
                WHERE d.draw_code = ? ORDER BY a.batch_id
                """, (rs, rowNum) -> new com.rcc.draw.draw.domain.allocation.Allocation(
                rs.getLong("batch_id"), rs.getLong("colour_id")), DRAW);

        return new CommitmentDocument(DRAW, eventId, lockedAt, algorithm,
                batchIds, colourIds, allocations, nonce);
    }

    private static String sha256Hex(String text) throws Exception {
        java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
        byte[] hash = digest.digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return java.util.HexFormat.of().formatHex(hash);
    }
}
