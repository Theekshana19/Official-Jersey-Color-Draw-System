package com.rcc.jerseydraw.draw.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * The result: one batch, one colour, one draw.
 *
 * Note what this class does not have — no setters, no update methods, no version column, no status.
 * A row is constructed inside the lock transaction and never touched again. Reveal progress lives on
 * {@link DrawParticipantEntity} so that revealing a colour requires no write here at all.
 *
 * The database backs this up: `uq_draw_allocations_draw_batch` and `uq_draw_allocations_draw_colour`
 * make a duplicate impossible, and an INSTEAD OF UPDATE, DELETE trigger rejects any attempt to
 * change or remove a row even from a SQL console.
 */
@Entity
@Table(name = "draw_allocations")
public class DrawAllocationEntity {

    /**
     * Sequence rather than identity: the V9 immutability trigger makes SQL Server reject the OUTPUT
     * clause the driver would otherwise use to read an IDENTITY value back. Keeping the trigger matters
     * more than keeping IDENTITY.
     */
    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "draw_allocations_seq")
    @SequenceGenerator(name = "draw_allocations_seq", sequenceName = "seq_draw_allocations",
            allocationSize = 1)
    private Long id;

    @Column(name = "draw_id", nullable = false, updatable = false)
    private Long drawId;

    @Column(name = "batch_id", nullable = false, updatable = false)
    private Long batchId;

    @Column(name = "colour_id", nullable = false, updatable = false)
    private Long colourId;

    @Column(name = "created_at", nullable = false, insertable = false, updatable = false)
    private Instant createdAt;

    protected DrawAllocationEntity() {
    }

    public DrawAllocationEntity(Long drawId, Long batchId, Long colourId) {
        this.drawId = drawId;
        this.batchId = batchId;
        this.colourId = colourId;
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

    public Long getColourId() {
        return colourId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
