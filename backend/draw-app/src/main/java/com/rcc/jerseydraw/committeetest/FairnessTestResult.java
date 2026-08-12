package com.rcc.jerseydraw.committeetest;

import com.rcc.jerseydraw.colour.ColourView;

import java.time.Instant;
import java.util.List;

/**
 * COMMITTEE_TEST_ONLY — see this package's README.
 *
 * The outcome of one temporary shuffle. Nothing here is persisted, and none of these ids refer to a row in
 * {@code draw_allocations}: they are a mapping that existed only for the length of one HTTP request.
 *
 * The summary is computed on the server from the engine's own output rather than by the browser, so what
 * the committee reads on screen is a statement about what the engine actually returned.
 *
 * @param runId      distinguishes one run from the next in the UI; not stored anywhere
 * @param ranAt      when the shuffle happened
 * @param algorithm  the frozen engine's version string, so the committee can compare it with the one on the
 *                   official verification package after the real draw
 * @param official   false, always, serialised deliberately so a screenshot of this payload can never be
 *                   mistaken for an official result
 */
public record FairnessTestResult(
        String runId,
        Instant ranAt,
        String algorithm,
        boolean official,
        Summary summary,
        List<Assignment> assignments,
        List<ColourView> unusedColours) {

    public record Assignment(
            long batchId,
            int batchYear,
            String displayName,
            String badgeInitials,
            String badgeUrl,
            ColourView colour) {
    }

    /**
     * What the committee is actually being asked to check.
     *
     * @param teams              batches that went into the shuffle
     * @param coloursOffered     colours that went in
     * @param uniqueAssignments  distinct batch→colour pairs that came out
     * @param duplicateColours   colours handed to more than one batch — must be zero
     * @param unassignedTeams    batches left without a colour — must be zero
     * @param validOneToOne      all of the above, checked here rather than trusted to the browser
     */
    public record Summary(
            int teams,
            int coloursOffered,
            int coloursUsed,
            int uniqueAssignments,
            int duplicateColours,
            int unassignedTeams,
            boolean validOneToOne) {
    }
}
