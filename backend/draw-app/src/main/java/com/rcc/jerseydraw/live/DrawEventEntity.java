package com.rcc.jerseydraw.live;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.Table;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * The durable record of a live event.
 *
 * Its purpose is delivery integrity and diagnosis, not truth. The current state of a draw is always read
 * from draws, draw_participants and draw_allocations; this table exists so that a sequence number survives a
 * restart and so that "what did the server broadcast, in what order" is answerable after the fact.
 */
@Entity
@Table(name = "draw_events")
public class DrawEventEntity {

    /** Sequence rather than identity, because of the append-only trigger. See V6 for the same reasoning. */
    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "draw_events_seq")
    @SequenceGenerator(name = "draw_events_seq", sequenceName = "seq_draw_events", allocationSize = 1)
    private Long id;

    @Column(name = "draw_id", nullable = false, updatable = false)
    private Long drawId;

    @Column(name = "sequence_number", nullable = false, updatable = false)
    private long sequenceNumber;

    @Column(name = "event_id", nullable = false, length = 40, updatable = false)
    private String eventId;

    @Enumerated(EnumType.STRING)
    @Column(name = "event_type", nullable = false, length = 60, updatable = false)
    private DrawEventType eventType;

    @Column(name = "payload_json", columnDefinition = "NVARCHAR(MAX)", updatable = false)
    private String payloadJson;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    protected DrawEventEntity() {
    }

    DrawEventEntity(Long drawId, long sequenceNumber, String eventId, DrawEventType eventType,
                    String payloadJson, Instant occurredAt) {
        this.drawId = drawId;
        this.sequenceNumber = sequenceNumber;
        this.eventId = eventId;
        this.eventType = eventType;
        this.payloadJson = payloadJson;
        this.occurredAt = occurredAt.truncatedTo(ChronoUnit.MILLIS);
    }

    public Long getId() {
        return id;
    }

    public Long getDrawId() {
        return drawId;
    }

    public long getSequenceNumber() {
        return sequenceNumber;
    }

    public String getEventId() {
        return eventId;
    }

    public DrawEventType getEventType() {
        return eventType;
    }

    public String getPayloadJson() {
        return payloadJson;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }
}
