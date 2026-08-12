package com.rcc.jerseydraw.security;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * A team leader's credential for one draw.
 *
 * Only the SHA-256 hash of the token is stored. The plaintext exists once, in the QR link handed to
 * that leader, and cannot be recovered from here — so a copy of this database does not let anyone
 * reveal on a batch's behalf.
 */
@Entity
@Table(name = "team_sessions")
public class TeamSessionEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "draw_id", nullable = false)
    private Long drawId;

    @Column(name = "batch_id", nullable = false)
    private Long batchId;

    @Column(name = "token_hash", nullable = false, length = 64)
    private String tokenHash;

    @Column(name = "device_session_id", length = 64)
    private String deviceSessionId;

    @Column(nullable = false)
    private boolean active = true;

    @Column(name = "created_at", nullable = false, insertable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "last_seen_at")
    private Instant lastSeenAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    protected TeamSessionEntity() {
    }

    TeamSessionEntity(Long drawId, Long batchId, String tokenHash) {
        this.drawId = drawId;
        this.batchId = batchId;
        this.tokenHash = tokenHash;
        this.active = true;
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

    public boolean isActive() {
        return active;
    }

    public String getDeviceSessionId() {
        return deviceSessionId;
    }

    public Instant getLastSeenAt() {
        return lastSeenAt;
    }

    public Instant getRevokedAt() {
        return revokedAt;
    }

    void replaceToken(String tokenHash) {
        this.tokenHash = tokenHash;
        this.active = true;
        this.revokedAt = null;
    }

    void touch() {
        this.lastSeenAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
    }

    void revoke() {
        this.active = false;
        this.revokedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
    }
}
