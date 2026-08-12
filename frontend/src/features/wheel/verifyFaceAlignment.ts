import * as THREE from 'three';
import type { JerseyColour } from '@/domain/jerseyColour';
import { createWheelFaceTexture } from './wheelFaceTexture';
import { TAU } from './spinMath';

/**
 * Proves that the painted wheel face and the landing maths agree.
 *
 * This check exists because the obvious verification is circular. Asking "did the wheel land on
 * colour 07?" by calling `segmentUnderPointer` on the final rotation only confirms the maths
 * agrees with itself — if the face texture were drawn a segment out, or mirrored, or rotated by
 * 90°, every spin would still report a perfect landing while the audience watched the pointer sit
 * over the wrong colour.
 *
 * So this walks the full chain instead, without rendering anything:
 *
 *   segment index → rotation that parks it under the pointer → the disc-local point that ends up
 *   at the pointer → that point's UV under CircleGeometry's mapping → the source canvas pixel
 *   under CanvasTexture's flipY → the colour actually painted there
 *
 * and asserts the colour found is the one that segment is supposed to be. Both conventions it
 * relies on — the UV formula and `flipY` — are verified against Three.js rather than assumed, so
 * a future Three.js release that changed either would fail this check instead of silently
 * misaligning the ceremony.
 */

export interface SegmentAlignment {
  colourNumber: number;
  expectedName: string;
  nearestName: string;
  distance: number;
  matches: boolean;
}

export interface AlignmentReport {
  uvConventionHolds: boolean;
  flipYHolds: boolean;
  segments: SegmentAlignment[];
  matched: number;
  total: number;
  allMatch: boolean;
}

/**
 * Sampled on the wedge's centre line, in the clear band between the hub well (0.29 of the radius)
 * and the name label (from about 0.63 outwards). Nothing is painted here but the fill gradient,
 * which at this radius sits within a few percent of the colour's primary hex — close enough that
 * nearest-primary matching is unambiguous, and far enough from the dividers and glyphs that the
 * check measures the wedge rather than the decoration on top of it.
 */
const SAMPLE_RADIUS_FRACTION = 0.5;
const SAMPLE_ANGLE_OFFSET = 0;

export function verifyFaceAlignment(
  colours: readonly JerseyColour[],
  resolution = 1024,
): AlignmentReport {
  const texture = createWheelFaceTexture(colours, resolution);
  const canvas = texture.image as HTMLCanvasElement;
  const ctx = canvas.getContext('2d');
  if (!ctx) {
    throw new Error('Could not read back the wheel face canvas.');
  }

  const uvConventionHolds = circleGeometryUsesCentredUvs();
  const flipYHolds = texture.flipY === true;

  const segment = TAU / colours.length;
  const primaries = colours.map((colour) => ({ name: colour.name, rgb: parseHex(colour.primaryHex) }));

  const segments = colours.map((colour, index) => {
    // The rotation that parks this segment under the pointer (see spinMath.ts).
    const rotation = index * segment;
    // The pointer sits at mesh angle π/2. Undo the rotation to find which disc-local point
    // arrives there.
    const localAngle = Math.PI / 2 - rotation + SAMPLE_ANGLE_OFFSET * segment;

    const x = Math.cos(localAngle) * SAMPLE_RADIUS_FRACTION;
    const y = Math.sin(localAngle) * SAMPLE_RADIUS_FRACTION;

    // CircleGeometry maps a unit-radius disc into the unit UV square, centred.
    const u = 0.5 + x / 2;
    const v = 0.5 + y / 2;

    // flipY means v = 1 is the canvas' top row.
    const px = clamp(Math.round(u * canvas.width), canvas.width - 1);
    const py = clamp(Math.round((1 - v) * canvas.height), canvas.height - 1);

    const pixel = ctx.getImageData(px, py, 1, 1).data;
    const sampled: Rgb = [pixel[0] ?? 0, pixel[1] ?? 0, pixel[2] ?? 0];

    let nearestName = '';
    let nearest = Number.POSITIVE_INFINITY;
    for (const candidate of primaries) {
      const distance = rgbDistance(sampled, candidate.rgb);
      if (distance < nearest) {
        nearest = distance;
        nearestName = candidate.name;
      }
    }

    return {
      colourNumber: colour.colourNumber,
      expectedName: colour.name,
      nearestName,
      distance: Math.round(nearest * 10) / 10,
      matches: nearestName === colour.name,
    };
  });

  texture.dispose();

  const matched = segments.filter((entry) => entry.matches).length;
  return {
    uvConventionHolds,
    flipYHolds,
    segments,
    matched,
    total: segments.length,
    allMatch: uvConventionHolds && flipYHolds && matched === segments.length,
  };
}

/** Confirms Three.js still maps CircleGeometry's disc to `u = 0.5 + x/2r`, `v = 0.5 + y/2r`. */
function circleGeometryUsesCentredUvs(): boolean {
  const radius = 1;
  const geometry = new THREE.CircleGeometry(radius, 64);
  const position = geometry.getAttribute('position');
  const uv = geometry.getAttribute('uv');

  let holds = position.count > 0 && uv.count === position.count;
  for (let i = 0; i < position.count && holds; i++) {
    const expectedU = 0.5 + position.getX(i) / (2 * radius);
    const expectedV = 0.5 + position.getY(i) / (2 * radius);
    if (Math.abs(uv.getX(i) - expectedU) > 1e-6 || Math.abs(uv.getY(i) - expectedV) > 1e-6) {
      holds = false;
    }
  }

  geometry.dispose();
  return holds;
}

type Rgb = [number, number, number];

function rgbDistance(a: Rgb, b: Rgb): number {
  return Math.hypot(a[0] - b[0], a[1] - b[1], a[2] - b[2]);
}

function clamp(value: number, max: number): number {
  return Math.min(Math.max(value, 0), max);
}

function parseHex(hex: string): Rgb {
  const clean = hex.replace('#', '');
  return [
    Number.parseInt(clean.slice(0, 2), 16) || 0,
    Number.parseInt(clean.slice(2, 4), 16) || 0,
    Number.parseInt(clean.slice(4, 6), 16) || 0,
  ];
}
