package com.rcc.jerseydraw.live;

import com.rcc.jerseydraw.colour.ColourView;
import com.rcc.jerseydraw.draw.domain.DrawCategory;
import com.rcc.jerseydraw.draw.domain.RevealMethod;

import java.time.Instant;
import java.util.List;

/**
 * The envelope every live event is delivered in, plus the explicit payload shapes.
 *
 * No JPA entity is ever serialised onto the wire. Each payload below is a record written by hand, listing
 * exactly the fields that surface is entitled to — which is what makes the redaction rule checkable by
 * reading one file rather than by auditing every call site.
 *
 * <h2>Round identity</h2>
 *
 * Every event names the round it came from — {@code drawCode}, {@code category}, {@code roundOrder} — and the
 * event it belongs to. That is what lets one projector connection follow the whole ceremony: it subscribes to
 * the event, receives Senior's events and then Junior's, and labels each from the envelope rather than from
 * anything it has to remember. {@code category} is null for a draw created before the Senior/Junior split.
 *
 * @param eventId        stable identifier, so a client can recognise a duplicate delivery
 * @param eventCode      which event this belongs to, for clients subscribed at the event level
 * @param drawCode       which round this concerns
 * @param category       SENIOR or JUNIOR, or null for an uncategorised draw
 * @param roundOrder     1 for Senior, 2 for Junior, or null when there is no category
 * @param eventType      what happened
 * @param sequenceNumber monotonically increasing within a round; the client's gap detector keys off this
 * @param occurredAt     when the server committed it
 * @param payload        one of the records declared below, never an entity
 */
public record DrawLiveEvent(
        String eventId,
        String eventCode,
        String drawCode,
        DrawCategory category,
        Integer roundOrder,
        DrawEventType eventType,
        long sequenceNumber,
        Instant occurredAt,
        Object payload) {

    /**
     * A lifecycle transition.
     *
     * No counts here, deliberately. Every consumer re-reads the authoritative snapshot on receiving an event,
     * and computing counts meant scanning all twenty participant rows inside a transaction holding the draw's
     * write lock — which deadlocked under simultaneous reveals. An event says what happened; REST says what is.
     */
    public record StatePayload(String status) {
    }

    public record AttendancePayload(
            long batchId,
            String displayName,
            String badgeInitials,
            String attendanceStatus) {
    }

    /** Identity only. Presence is not a result, and this payload has no field that could carry one. */
    public record TeamLinkIssuedPayload(long batchId, String displayName, String badgeInitials) {
    }

    public record TeamConnectedPayload(long batchId, String displayName, String badgeInitials) {
    }

    /** Identity only. Presence is not a result, and this payload has no field that could carry one. */
    public record TeamDisconnectedPayload(long batchId, String displayName, String badgeInitials) {
    }

    /**
     * The lock. Carries what the projector needs to display and what an observer needs to record, and
     * nothing that could reveal who got what.
     */
    public record LockedPayload(
            int allocatedCount,
            int unusedColourCount,
            String algorithmVersion,
            String commitmentHash,
            String commitmentDisplay,
            Instant lockedAt) {
    }

    /**
     * A spin in flight. Identity only — no colour field exists on this record, so there is nothing to
     * accidentally populate.
     */
    public record RevealStartedPayload(long batchId, String displayName, String badgeInitials) {
    }

    /** A finished reveal. The first and only payload that carries a colour, and only the one just shown. */
    public record RevealedPayload(
            long batchId,
            String displayName,
            String badgeInitials,
            ColourView colour,
            Instant revealedAt,
            RevealMethod method) {
    }

    public record CompletedPayload(
            int revealedCount,
            String commitmentHash,
            Instant completedAt) {
    }

    public record CancelledPayload(String reason, Instant cancelledAt) {
    }

    /**
     * The next round may be locked. Identity only — nothing about it has been drawn yet, so there is nothing
     * it could leak.
     */
    public record NextRoundPayload(
            DrawCategory category,
            String drawCode,
            int roundOrder,
            int eligibleBatches,
            int activeColours) {
    }

    /** The whole ceremony is finished. Carries each round's commitment, which is already public. */
    public record CeremonyCompletedPayload(
            String eventCode,
            List<RoundSummary> rounds,
            Instant completedAt) {

        public record RoundSummary(
                DrawCategory category,
                String drawCode,
                int roundOrder,
                int revealedCount,
                String commitmentHash) {
        }
    }

    /**
     * Sent to a client immediately on connect, before any event.
     *
     * It tells the client the sequence number the server is currently at, so the client can set its
     * baseline from a REST snapshot and know whether it is behind. Without it, a client joining mid-ceremony
     * has no way to tell a genuinely new event from one it should already have seen.
     */
    public record Hello(
            String drawCode,
            long currentSequence,
            Instant serverTime,
            String note) {
    }
}
