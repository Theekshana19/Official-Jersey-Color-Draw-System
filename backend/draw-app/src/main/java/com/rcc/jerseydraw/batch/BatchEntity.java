package com.rcc.jerseydraw.batch;

import com.rcc.draw.draw.domain.ParticipationStatus;
import com.rcc.jerseydraw.draw.domain.DrawCategory;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * An A/L batch taking part in the tournament.
 *
 * `eligibilityStatus` reuses the core domain's {@link ParticipationStatus} rather than declaring a
 * parallel enum, so there is a single vocabulary for "is this batch in the draw" across the pure
 * domain, the persistence layer and the API.
 *
 * Attendance is deliberately absent from this class. It belongs to a draw rather than to a batch, and
 * lives on DrawParticipantEntity. Keeping them in different tables is what makes it structurally hard
 * to confuse the two.
 */
@Entity
@Table(name = "batches")
public class BatchEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "event_id", nullable = false)
    private Long eventId;

    @Column(name = "batch_year", nullable = false)
    private int batchYear;

    @Column(name = "display_name", nullable = false, length = 80)
    private String displayName;

    @Column(name = "badge_url", length = 400)
    private String badgeUrl;

    @Column(name = "team_leader_name", length = 120)
    private String teamLeaderName;

    /**
     * Which category round this batch draws in.
     *
     * Nullable on purpose. An uncategorised batch is a validation failure the committee has to resolve
     * before a round can lock, not something to paper over with a default — a batch quietly defaulted into
     * Senior because nobody set it is exactly the mistake the category validation exists to catch.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "draw_category", length = 10)
    private DrawCategory drawCategory;

    @Enumerated(EnumType.STRING)
    @Column(name = "eligibility_status", nullable = false, length = 20)
    private ParticipationStatus eligibilityStatus = ParticipationStatus.ELIGIBLE;

    @Column(nullable = false)
    private boolean active = true;

    @Column(name = "created_at", nullable = false, insertable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    protected BatchEntity() {
    }

    public BatchEntity(Long eventId, int batchYear, String displayName, String teamLeaderName) {
        this.eventId = eventId;
        this.batchYear = batchYear;
        this.displayName = displayName;
        this.teamLeaderName = teamLeaderName;
        this.eligibilityStatus = ParticipationStatus.ELIGIBLE;
        this.active = true;
        this.updatedAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public Long getEventId() {
        return eventId;
    }

    public int getBatchYear() {
        return batchYear;
    }

    public String getDisplayName() {
        return displayName;
    }

    public String getBadgeUrl() {
        return badgeUrl;
    }

    public String getTeamLeaderName() {
        return teamLeaderName;
    }

    public ParticipationStatus getEligibilityStatus() {
        return eligibilityStatus;
    }

    public boolean isActive() {
        return active;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    /** "2016 A/L" reads as "16" on a badge; 2000 reads as "00". */
    public String badgeInitials() {
        return String.format("%02d", batchYear % 100);
    }

    public void update(int batchYear, String displayName, String teamLeaderName, String badgeUrl) {
        this.batchYear = batchYear;
        this.displayName = displayName;
        this.teamLeaderName = teamLeaderName;
        this.badgeUrl = badgeUrl;
        this.updatedAt = Instant.now();
    }

    public void changeEligibility(ParticipationStatus status) {
        this.eligibilityStatus = status;
        this.updatedAt = Instant.now();
    }

    public DrawCategory getDrawCategory() {
        return drawCategory;
    }

    /**
     * Moves this batch between category rounds.
     *
     * Whether the move is allowed at all is decided above this class, by whether that category's round has
     * locked — an entity setter is the wrong place to enforce a rule that depends on the state of another
     * aggregate.
     */
    public void changeDrawCategory(DrawCategory category) {
        this.drawCategory = category;
        this.updatedAt = Instant.now();
    }

    /** Soft-hide from ceremony and allocation. History stays on completed draws. */
    public void deactivate() {
        this.active = false;
        this.updatedAt = Instant.now();
    }

    public void reactivate() {
        this.active = true;
        this.updatedAt = Instant.now();
    }
}
