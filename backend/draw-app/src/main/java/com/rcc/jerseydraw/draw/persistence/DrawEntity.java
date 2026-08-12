package com.rcc.jerseydraw.draw.persistence;

import com.rcc.draw.draw.domain.DrawStatus;
import com.rcc.jerseydraw.draw.domain.DrawCategory;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * One official draw attempt.
 *
 * The {@code commitmentNonce} on this entity is a secret until the draw completes. It is never mapped
 * into any response DTO before then — see DrawResponses and the redaction tests. Its purpose is to
 * stop an observer brute-forcing the twenty hidden allocations out of the published hash, since 20!
 * is only about 2^61.
 *
 * `lockedAt` is truncated to milliseconds on the way in. The commitment hashes it at millisecond
 * precision, so a value that kept microseconds would serialise differently after being re-read from
 * SQL Server and verification would fail after a restart. The column is DATETIME2(3) for the same
 * reason; both halves of that agreement are needed.
 */
@Entity
@Table(name = "draws")
public class DrawEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "event_id", nullable = false)
    private Long eventId;

    @Column(name = "draw_code", nullable = false, length = 40)
    private String drawCode;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private DrawStatus status = DrawStatus.DRAFT;

    /**
     * Which category this draw allocates, and where it sits in the ceremony.
     *
     * This is what makes a draw a round. Everything a category round needs — its own status, its own
     * commitment and nonce, its own allocations under {@code UNIQUE(draw_id, colour_id)}, its own live
     * event sequence, its own team tokens — a draw already had; the category names which round it is.
     *
     * Consequently a Senior and a Junior batch may hold the same colour, because their allocations sit
     * under different {@code draw_id} values, while two Seniors cannot, because theirs do not.
     *
     * Nullable for the draws that predate categories. See docs/04-category-rounds.md.
     */
    @Enumerated(EnumType.STRING)
    @Column(length = 10)
    private DrawCategory category;

    @Column(name = "round_order")
    private Integer roundOrder;

    /**
     * Which Senior+Junior pair this round belongs to. Start New increments this so overview and lock-order
     * always address the current ceremony, not a completed one.
     */
    @Column(name = "ceremony_series")
    private Integer ceremonySeries;

    @Column(name = "algorithm_version", length = 60)
    private String algorithmVersion;

    @Column(name = "commitment_hash", length = 64)
    private String commitmentHash;

    @Column(name = "commitment_nonce", length = 64)
    private String commitmentNonce;

    @Column(name = "locked_at")
    private Instant lockedAt;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    @Column(name = "cancellation_reason", length = 500)
    private String cancellationReason;

    @Version
    @Column(nullable = false)
    private Long version;

    /**
     * The last live-event sequence number issued for this draw.
     *
     * Persisted rather than held in memory so that it survives a restart. If it reset, every connected client
     * would treat the next event as older than what it already had and silently ignore it — the ceremony would
     * look frozen while actually being fine. Incremented by a single atomic UPDATE in
     * {@code DrawEventRepository.incrementSequence}, never by reading and writing from Java.
     */
    @Column(name = "live_event_sequence", nullable = false)
    private long liveEventSequence;

    @Column(name = "created_at", nullable = false, insertable = false, updatable = false)
    private Instant createdAt;

    protected DrawEntity() {
    }

    public DrawEntity(Long eventId, String drawCode) {
        this.eventId = eventId;
        this.drawCode = drawCode;
        this.status = DrawStatus.DRAFT;
    }

    public Long getId() {
        return id;
    }

    public Long getEventId() {
        return eventId;
    }

    public String getDrawCode() {
        return drawCode;
    }

    /** Null for a draw created before categories existed, which is allocated as one undivided round. */
    public DrawCategory getCategory() {
        return category;
    }

    public Integer getRoundOrder() {
        return roundOrder;
    }

    /** Set once, when the round is created; a locked round's category can never be reinterpreted. */
    public void assignCategory(DrawCategory category) {
        this.category = category;
        this.roundOrder = category == null ? null : category.roundOrder();
    }

    public Integer getCeremonySeries() {
        return ceremonySeries;
    }

    public void assignCeremonySeries(int series) {
        this.ceremonySeries = series;
    }

    public DrawStatus getStatus() {
        return status;
    }

    public String getAlgorithmVersion() {
        return algorithmVersion;
    }

    public String getCommitmentHash() {
        return commitmentHash;
    }

    /**
     * The commitment nonce. Callers must not put this in a response before the draw is
     * {@link DrawStatus#COMPLETED}.
     */
    public String getCommitmentNonce() {
        return commitmentNonce;
    }

    public Instant getLockedAt() {
        return lockedAt;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public Instant getCompletedAt() {
        return completedAt;
    }

    public Instant getCancelledAt() {
        return cancelledAt;
    }

    public String getCancellationReason() {
        return cancellationReason;
    }

    public Long getVersion() {
        return version;
    }

    public long getLiveEventSequence() {
        return liveEventSequence;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void changeStatus(DrawStatus status) {
        this.status = status;
    }

    /** Applied inside the lock transaction, all at once. */
    public void applyLock(String algorithmVersion, String commitmentHash, String nonce, Instant lockedAt) {
        this.algorithmVersion = algorithmVersion;
        this.commitmentHash = commitmentHash;
        this.commitmentNonce = nonce;
        this.lockedAt = lockedAt.truncatedTo(ChronoUnit.MILLIS);
        this.status = DrawStatus.LOCKED;
    }

    public void openCeremony(Instant at) {
        this.startedAt = at.truncatedTo(ChronoUnit.MILLIS);
        this.status = DrawStatus.LIVE;
    }

    public void complete(Instant at) {
        this.completedAt = at.truncatedTo(ChronoUnit.MILLIS);
        this.status = DrawStatus.COMPLETED;
    }

    public void cancel(String reason, Instant at) {
        this.cancellationReason = reason;
        this.cancelledAt = at.truncatedTo(ChronoUnit.MILLIS);
        this.status = DrawStatus.CANCELLED;
    }

    public boolean hasAllocations() {
        return status.hasAllocations();
    }
}
