# Supplied reference material

Design and brand material from the Past Pupils' Cricket Association of Rajapaksha Central College,
Weeraketiya. Reference only — not build inputs.

## Brand marks

Live brand assets are in [`frontend/public/brand/`](../../frontend/public/brand) so the app can
serve them:

| File | Use |
|---|---|
| `rcc-legends-2026-wordmark.jpg` | League wordmark — masthead on admin, team and projector screens |
| `rcc-legends-emblem.jpg` | Circular batsman emblem — favicon, loading states, hub detail |

Both are currently JPEGs on white. Before Phase 2 they should be re-exported as **SVG or
transparent PNG**: the whole product sits on a near-black stage, and a white-boxed logo on a
charcoal masthead will look wrong on every screen. The palette they establish —
deep red `#B3161C`, gold `#F0B323`, black, white — is what `frontend/src/styles.css` uses.

## Jersey mockups — `jerseys/`

Seven Draco Design mockups (front and back, CSE / IIUC), each carrying a slot number in the
bottom-left corner.

**These numbers do not match the development colour list**, and that matters. The mockups number:

| Mockup number | Actual colour |
|---|---|
| 06 | Purple |
| 07 | Bright blue |
| 10 | Lime green |
| 11 | Magenta / pink |
| 16 | Dark green with gold |
| 17 | Navy with orange |
| 20 | Black with gold |

whereas [`00-domain-model.md` §8](../00-domain-model.md) has `06 Navy Blue`, `07 Purple`,
`11 Teal`, `16 Violet`, `17 Black`, `20 White`.

The development set is placeholder data, so there is nothing to fix yet — but when the real
twenty designs arrive, **the designer's numbering becomes authoritative** and the colour table has
to be re-keyed from it: each slot's `colourNumber`, `name`, `primaryHex`, `secondaryHex`,
`accentHex` and both artwork images taken from the actual jersey.

Two things make that a data change rather than a code change, and both are worth preserving:

- the wheel face is generated from `DEVELOPMENT_COLOURS`, not traced from an image, so re-keying
  the table redraws the wheel;
- `accentHex` per colour is what keeps the segment numbers legible, so a light jersey such as the
  lime-green one gets dark text without a special case.

The mockups also show these are **full sublimated designs**, not flat colours — patterned panels,
contrast collars, gold piping. The jersey reveal in Phase 5 should therefore show the actual front
and back artwork, with the colour name as the caption. A flat colour swatch would undersell what
the batches are actually receiving.

## Association material — `association/`

Context for tone and branding, not assets to ship: the league announcement, the announcement
poster, and the 2026/27 executive committee. Useful when deciding how formal the projector screens
should read.

## Provenance

Supplied by the project owner on 10 August 2026. Third-party marks (Draco Design, IIUC) appear in
the mockups because the designer's templates carry them; they are not part of this product.
