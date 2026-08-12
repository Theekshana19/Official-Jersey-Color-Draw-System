package com.rcc.jerseydraw.colour;

/**
 * A jersey colour as the frontend sees it. Field names match {@code JerseyColourDto} in
 * docs/02-api-contract.md §2 so the React types need no translation layer.
 *
 * Only ever constructed for a colour the caller is entitled to see: the wheel face (all colours, public
 * by design) or a revealed result.
 */
public record ColourView(
        Long id,
        int colourNumber,
        String name,
        String primaryHex,
        String secondaryHex,
        String accentHex,
        String frontImageUrl,
        String backImageUrl) {

    public static ColourView of(JerseyColourEntity colour) {
        return new ColourView(
                colour.getId(),
                colour.getSlotNumber(),
                colour.getName(),
                colour.getPrimaryHex(),
                colour.getSecondaryHex(),
                colour.getAccentHex(),
                colour.getFrontArtworkUrl(),
                colour.getBackArtworkUrl());
    }
}
