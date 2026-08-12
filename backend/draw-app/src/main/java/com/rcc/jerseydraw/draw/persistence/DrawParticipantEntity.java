package com.rcc.jerseydraw.draw.persistence;

import com.rcc.draw.draw.domain.AttendanceStatus;
import com.rcc.draw.draw.domain.ParticipationStatus;
import com.rcc.jerseydraw.draw.domain.RevealMethod;
import com.rcc.jerseydraw.draw.domain.RevealStatus;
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
 * A batch's participation in one draw: its live attendance, and its progress through revealing.
 *
 * Reveal progress lives here rather than on the allocation, which is what lets an allocation row be
 * genuinely insert-once. Revealing never touches the result.
 */
@Entity
@Table(name = "draw_participants")
public class DrawParticipantEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "draw_id", nullable = false)
    private Long drawId;

    @Column(name = "batch_id", nullable = false)
    private Long batchId;

    @Enumerated(EnumType.STRING)
    @Column(name = "attendance_status", nullable = false, length = 20)
    private AttendanceStatus attendanceStatus = AttendanceStatus.NOT_READY;

    @Enumerated(EnumType.STRING)
    @Column(name = "reveal_status", nullable = false, length = 20)
    private RevealStatus revealStatus = RevealStatus.UNREVEALED;

    @Enumerated(EnumType.STRING)
    @Column(name = "reveal_method", length = 20)
    private RevealMethod revealMethod;

    @Column(name = "included_in_allocation", nullable = false)
    private boolean includedInAllocation;

    @Column(name = "snapshot_display_name", length = 80)
    private String snapshotDisplayName;

    @Enumerated(EnumType.STRING)
    @Column(name = "snapshot_eligibility", length = 20)
    private ParticipationStatus snapshotEligibility;

    @Column(name = "ready_at")
    private Instant readyAt;

    @Column(name = "revealed_at")
    private Instant revealedAt;

    @Version
    @Column(nullable = false)
    private Long version;

    @Column(name = "created_at", nullable = false, insertable = false, updatable = false)
    private Instant createdAt;

    protected DrawParticipantEntity() {
    }

    public DrawParticipantEntity(Long drawId, Long batchId, AttendanceStatus attendanceStatus) {
        this.drawId = drawId;
        this.batchId = batchId;
        this.attendanceStatus = attendanceStatus;
        this.revealStatus = RevealStatus.UNREVEALED;
        if (attendanceStatus == AttendanceStatus.READY) {
            this.readyAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        }
    }

    public Long getId() {
        return id;
    }

    public Long getDrawId() {
        return drawId;
    }

    public Long getBatchId() {
        return batchId;
    }

    public AttendanceStatus getAttendanceStatus() {
        return attendanceStatus;
    }

    public RevealStatus getRevealStatus() {
        return revealStatus;
    }

    public RevealMethod getRevealMethod() {
        return revealMethod;
    }

    public boolean isIncludedInAllocation() {
        return includedInAllocation;
    }

    public String getSnapshotDisplayName() {
        return snapshotDisplayName;
    }

    public ParticipationStatus getSnapshotEligibility() {
        return snapshotEligibility;
    }

    public Instant getReadyAt() {
        return readyAt;
    }

    public Instant getRevealedAt() {
        return revealedAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void changeAttendance(AttendanceStatus status) {
        this.attendanceStatus = status;
        if (status == AttendanceStatus.READY && readyAt == null) {
            this.readyAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        }
    }

    /** Written during the lock transaction: the frozen record of what this draw ran against. */
    public void freezeSnapshot(String displayName, ParticipationStatus eligibility, boolean included) {
        this.snapshotDisplayName = displayName;
        this.snapshotEligibility = eligibility;
        this.includedInAllocation = included;
    }

    /**
     * Releases this batch's result. Write-once: the first call fixes the timestamp and method, and
     * later calls are no-ops so a retry, a double click or an admin repeating the action cannot
     * rewrite what happened.
     *
     * @return true if this call was the one that released it
     */
    public boolean release(RevealMethod method, Instant at) {
        if (revealStatus.isReleased()) {
            return false;
        }
        this.revealStatus = RevealStatus.REVEALING;
        this.revealMethod = method;
        this.revealedAt = at.truncatedTo(ChronoUnit.MILLIS);
        return true;
    }

    /** Publishes to the public surfaces. Idempotent. */
    public void publish() {
        if (revealStatus == RevealStatus.REVEALING) {
            this.revealStatus = RevealStatus.REVEALED;
        }
    }
}
