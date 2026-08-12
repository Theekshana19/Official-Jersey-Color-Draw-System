package com.rcc.jerseydraw.colour;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * An official jersey colour slot.
 *
 * Every field here is committee-editable data. The slot number, the three hex values and both artwork
 * URLs get re-keyed wholesale when the official jersey designs arrive; nothing in the application ties
 * a slot number to a particular colour, which is what keeps that a data change rather than a code
 * change.
 */
@Entity
@Table(name = "jersey_colours")
public class JerseyColourEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "event_id", nullable = false)
    private Long eventId;

    @Column(name = "slot_number", nullable = false)
    private int slotNumber;

    @Column(nullable = false, length = 80)
    private String name;

    @Column(name = "primary_hex", nullable = false, length = 7)
    private String primaryHex;

    @Column(name = "secondary_hex", nullable = false, length = 7)
    private String secondaryHex;

    @Column(name = "accent_hex", nullable = false, length = 7)
    private String accentHex;

    @Column(name = "front_artwork_url", length = 400)
    private String frontArtworkUrl;

    @Column(name = "back_artwork_url", length = 400)
    private String backArtworkUrl;

    @Column(nullable = false)
    private boolean active = true;

    @Column(name = "display_order", nullable = false)
    private int displayOrder;

    @Column(name = "created_at", nullable = false, insertable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    protected JerseyColourEntity() {
    }

    public JerseyColourEntity(Long eventId, int slotNumber, String name, String primaryHex,
                              String secondaryHex, String accentHex, int displayOrder) {
        this.eventId = eventId;
        this.slotNumber = slotNumber;
        this.name = name;
        this.primaryHex = primaryHex;
        this.secondaryHex = secondaryHex;
        this.accentHex = accentHex;
        this.displayOrder = displayOrder;
        this.active = true;
        this.updatedAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public Long getEventId() {
        return eventId;
    }

    public int getSlotNumber() {
        return slotNumber;
    }

    public String getName() {
        return name;
    }

    public String getPrimaryHex() {
        return primaryHex;
    }

    public String getSecondaryHex() {
        return secondaryHex;
    }

    public String getAccentHex() {
        return accentHex;
    }

    public String getFrontArtworkUrl() {
        return frontArtworkUrl;
    }

    public String getBackArtworkUrl() {
        return backArtworkUrl;
    }

    public boolean isActive() {
        return active;
    }

    public int getDisplayOrder() {
        return displayOrder;
    }

    public void update(int slotNumber, String name, String primaryHex, String secondaryHex,
                       String accentHex, String frontArtworkUrl, String backArtworkUrl,
                       boolean active, int displayOrder) {
        this.slotNumber = slotNumber;
        this.name = name;
        this.primaryHex = primaryHex;
        this.secondaryHex = secondaryHex;
        this.accentHex = accentHex;
        this.frontArtworkUrl = frontArtworkUrl;
        this.backArtworkUrl = backArtworkUrl;
        this.active = active;
        this.displayOrder = displayOrder;
        this.updatedAt = Instant.now();
    }
}
