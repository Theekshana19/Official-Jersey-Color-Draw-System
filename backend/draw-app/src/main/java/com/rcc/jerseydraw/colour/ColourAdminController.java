package com.rcc.jerseydraw.colour;

import com.rcc.jerseydraw.batch.BatchSetupGuard;
import com.rcc.jerseydraw.event.EventLookup;
import com.rcc.jerseydraw.shared.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Colour slot setup.
 *
 * Everything about a slot is editable data — the number, the three hex values, both artwork URLs, the
 * active flag and the display order. That is what makes re-keying the table to the designer's official
 * numbering a data change rather than a code change when the real jerseys arrive.
 *
 * Frozen once a draw is locked, for the same reason batches are.
 */
@RestController
@RequestMapping("/api/admin/colours")
public class ColourAdminController {

    private static final String HEX = "^#[0-9a-fA-F]{6}$";

    public record ColourRequest(
            @Min(1) @Max(99) int slotNumber,
            @NotBlank @Size(max = 80) String name,
            @Pattern(regexp = HEX, message = "must be #RRGGBB") String primaryHex,
            @Pattern(regexp = HEX, message = "must be #RRGGBB") String secondaryHex,
            @Pattern(regexp = HEX, message = "must be #RRGGBB") String accentHex,
            @Size(max = 400) String frontArtworkUrl,
            @Size(max = 400) String backArtworkUrl,
            boolean active,
            @Min(1) @Max(99) int displayOrder) {
    }

    public record ColourResponse(
            Long id,
            int colourNumber,
            String name,
            String primaryHex,
            String secondaryHex,
            String accentHex,
            String frontImageUrl,
            String backImageUrl,
            boolean active,
            int displayOrder) {

        static ColourResponse of(JerseyColourEntity colour) {
            return new ColourResponse(colour.getId(), colour.getSlotNumber(), colour.getName(),
                    colour.getPrimaryHex(), colour.getSecondaryHex(), colour.getAccentHex(),
                    colour.getFrontArtworkUrl(), colour.getBackArtworkUrl(),
                    colour.isActive(), colour.getDisplayOrder());
        }
    }

    private final JerseyColourRepository repository;
    private final EventLookup eventLookup;
    private final BatchSetupGuard setupGuard;

    public ColourAdminController(JerseyColourRepository repository, EventLookup eventLookup,
                                BatchSetupGuard setupGuard) {
        this.repository = repository;
        this.eventLookup = eventLookup;
        this.setupGuard = setupGuard;
    }

    @GetMapping
    public List<ColourResponse> list(@RequestParam(required = false) String eventCode) {
        Long eventId = eventLookup.resolve(eventCode).getId();
        return repository.findByEventIdOrderByDisplayOrderAscSlotNumberAsc(eventId).stream()
                .map(ColourResponse::of)
                .toList();
    }

    @PostMapping
    public ColourResponse create(@RequestParam(required = false) String eventCode,
                                 @Valid @RequestBody ColourRequest request) {
        Long eventId = eventLookup.resolve(eventCode).getId();
        setupGuard.assertEditable(eventId);
        assertSlotFree(eventId, request.slotNumber(), null);

        JerseyColourEntity colour = new JerseyColourEntity(eventId, request.slotNumber(), request.name(),
                request.primaryHex(), request.secondaryHex(), request.accentHex(), request.displayOrder());
        colour.update(request.slotNumber(), request.name(), request.primaryHex(), request.secondaryHex(),
                request.accentHex(), request.frontArtworkUrl(), request.backArtworkUrl(),
                request.active(), request.displayOrder());
        return ColourResponse.of(repository.save(colour));
    }

    @PutMapping("/{colourId}")
    public ColourResponse update(@PathVariable Long colourId, @Valid @RequestBody ColourRequest request) {
        JerseyColourEntity colour = repository.findById(colourId)
                .orElseThrow(() -> ApiException.notFound("COLOUR_NOT_FOUND", "No such colour slot."));
        setupGuard.assertEditable(colour.getEventId());
        assertSlotFree(colour.getEventId(), request.slotNumber(), colourId);

        colour.update(request.slotNumber(), request.name(), request.primaryHex(), request.secondaryHex(),
                request.accentHex(), request.frontArtworkUrl(), request.backArtworkUrl(),
                request.active(), request.displayOrder());
        return ColourResponse.of(repository.save(colour));
    }

    /**
     * Checked here as well as by the unique index, so the admin gets a readable message about a slot
     * clash rather than a bare integrity error.
     */
    private void assertSlotFree(Long eventId, int slotNumber, Long allowedId) {
        boolean taken = repository.findByEventIdOrderByDisplayOrderAscSlotNumberAsc(eventId).stream()
                .anyMatch(colour -> colour.getSlotNumber() == slotNumber
                        && !colour.getId().equals(allowedId));
        if (taken) {
            throw ApiException.conflict("SLOT_TAKEN", "Slot " + slotNumber + " is already used.");
        }
    }
}
