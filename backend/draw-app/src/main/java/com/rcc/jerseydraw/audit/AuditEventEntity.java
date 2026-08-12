package com.rcc.jerseydraw.audit;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * An append-only record of something that happened.
 *
 * `payloadJson` must never contain an unrevealed colour. The audit trail has to stay safe to read
 * during a live ceremony, and a log that recorded the allocation at lock time would be the easiest
 * place in the system to look up a result before it was announced.
 */
@Entity
@Table(name = "audit_events")
public class AuditEventEntity {

    /** Sequence rather than identity, for the same reason as DrawAllocationEntity: the append-only trigger. */
    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "audit_events_seq")
    @SequenceGenerator(name = "audit_events_seq", sequenceName = "seq_audit_events", allocationSize = 1)
    private Long id;

    @Column(name = "draw_id")
    private Long drawId;

    @Column(name = "event_type", nullable = false, length = 60)
    private String eventType;

    @Column(name = "actor_type", nullable = false, length = 20)
    private String actorType;

    @Column(name = "actor_id", length = 120)
    private String actorId;

    @Column(name = "entity_type", length = 60)
    private String entityType;

    @Column(name = "entity_id")
    private Long entityId;

    @Column(name = "payload_json", columnDefinition = "NVARCHAR(MAX)")
    private String payloadJson;

    @Column(name = "created_at", nullable = false, insertable = false, updatable = false)
    private Instant createdAt;

    protected AuditEventEntity() {
    }

    AuditEventEntity(Long drawId, String eventType, String actorType, String actorId,
                     String entityType, Long entityId, String payloadJson) {
        this.drawId = drawId;
        this.eventType = eventType;
        this.actorType = actorType;
        this.actorId = actorId;
        this.entityType = entityType;
        this.entityId = entityId;
        this.payloadJson = payloadJson;
    }

    public Long getId() {
        return id;
    }

    public Long getDrawId() {
        return drawId;
    }

    public String getEventType() {
        return eventType;
    }

    public String getActorType() {
        return actorType;
    }

    public String getActorId() {
        return actorId;
    }

    public String getEntityType() {
        return entityType;
    }

    public Long getEntityId() {
        return entityId;
    }

    public String getPayloadJson() {
        return payloadJson;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
