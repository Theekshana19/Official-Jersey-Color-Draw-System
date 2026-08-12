import * as THREE from 'three';
import type { JerseyColour } from '@/domain/jerseyColour';
import { TAU } from './spinMath';

/**
 * Draws the wheel face programmatically to a canvas and returns it as a texture.
 *
 * Why not twenty wedge meshes plus twenty 3D text meshes: on a twenty-segment wheel that is
 * roughly forty draw calls plus glyph geometry, every frame, on a phone. One texture on one
 * circle is a handful. The wheel is still entirely data-driven — nothing here is traced from an
 * image, and changing the colour set changes the face — we simply rasterise the flat detail once
 * and let Three.js supply the depth, metal and lighting around it.
 *
 * Canvas y grows downward while the mesh's y grows upward, so a mesh angle φ corresponds to canvas
 * angle −φ. Segment `i` therefore gets drawn centred on canvas angle `−π/2 + i·seg`, which puts
 * segment 0 at the top and lays the rest out clockwise — matching the convention documented in
 * `spinMath.ts`.
 */
export function createWheelFaceTexture(
  colours: readonly JerseyColour[],
  resolution: number,
): THREE.CanvasTexture {
  const canvas = document.createElement('canvas');
  canvas.width = resolution;
  canvas.height = resolution;

  const ctx = canvas.getContext('2d');
  if (!ctx) {
    throw new Error('Could not get a 2D canvas context for the wheel face.');
  }

  const size = resolution;
  const centre = size / 2;
  const outer = size / 2;
  const hubRadius = outer * 0.29;
  const segment = TAU / colours.length;

  ctx.clearRect(0, 0, size, size);

  colours.forEach((colour, index) => {
    const mid = -Math.PI / 2 + index * segment;
    const start = mid - segment / 2;
    const end = mid + segment / 2;

    ctx.beginPath();
    ctx.moveTo(centre, centre);
    ctx.arc(centre, centre, outer, start, end);
    ctx.closePath();

    const shade = ctx.createRadialGradient(centre, centre, hubRadius * 0.6, centre, centre, outer);
    shade.addColorStop(0, mix(colour.primaryHex, '#ffffff', 0.1));
    shade.addColorStop(0.62, colour.primaryHex);
    shade.addColorStop(1, mix(colour.primaryHex, colour.secondaryHex, 0.55));
    ctx.fillStyle = shade;
    ctx.fill();
  });

  drawDividers(ctx, centre, outer, hubRadius, colours.length, segment);
  drawLabels(ctx, colours, centre, outer, segment, size);
  drawEdgeBand(ctx, centre, outer);
  drawHubWell(ctx, centre, hubRadius);

  const texture = new THREE.CanvasTexture(canvas);
  texture.colorSpace = THREE.SRGBColorSpace;
  texture.anisotropy = 4;
  texture.needsUpdate = true;
  return texture;
}

function drawDividers(
  ctx: CanvasRenderingContext2D,
  centre: number,
  outer: number,
  hubRadius: number,
  count: number,
  segment: number,
): void {
  ctx.save();
  ctx.lineCap = 'butt';
  for (let index = 0; index < count; index++) {
    const boundary = -Math.PI / 2 + (index - 0.5) * segment;
    const cos = Math.cos(boundary);
    const sin = Math.sin(boundary);

    ctx.beginPath();
    ctx.moveTo(centre + cos * hubRadius, centre + sin * hubRadius);
    ctx.lineTo(centre + cos * outer, centre + sin * outer);
    ctx.strokeStyle = 'rgba(8, 8, 12, 0.85)';
    ctx.lineWidth = Math.max(2, outer * 0.009);
    ctx.stroke();

    ctx.beginPath();
    ctx.moveTo(centre + cos * hubRadius, centre + sin * hubRadius);
    ctx.lineTo(centre + cos * outer, centre + sin * outer);
    ctx.strokeStyle = 'rgba(217, 169, 58, 0.22)';
    ctx.lineWidth = Math.max(1, outer * 0.002);
    ctx.stroke();
  }
  ctx.restore();
}

function drawLabels(
  ctx: CanvasRenderingContext2D,
  colours: readonly JerseyColour[],
  centre: number,
  outer: number,
  segment: number,
  size: number,
): void {
  const numberSize = size * 0.052;
  const nameSize = size * 0.023;

  colours.forEach((colour, index) => {
    const mid = -Math.PI / 2 + index * segment;

    ctx.save();
    ctx.translate(centre, centre);
    ctx.rotate(mid + Math.PI / 2);
    ctx.textAlign = 'center';
    ctx.textBaseline = 'middle';
    ctx.fillStyle = colour.accentHex;

    ctx.font = `900 ${numberSize}px system-ui, "Segoe UI", Roboto, Helvetica, Arial, sans-serif`;
    ctx.fillText(String(colour.colourNumber).padStart(2, '0'), 0, -outer * 0.78);

    ctx.font = `700 ${nameSize}px system-ui, "Segoe UI", Roboto, Helvetica, Arial, sans-serif`;
    ctx.globalAlpha = 0.88;
    wrapName(ctx, colour.name.toUpperCase(), -outer * 0.66, nameSize * 1.15, segment * outer * 0.62);
    ctx.restore();
  });
}

/** Splits a two-word colour name across two lines so "EMERALD GREEN" fits its wedge. */
function wrapName(
  ctx: CanvasRenderingContext2D,
  name: string,
  y: number,
  lineHeight: number,
  maxWidth: number,
): void {
  if (ctx.measureText(name).width <= maxWidth || !name.includes(' ')) {
    ctx.fillText(name, 0, y);
    return;
  }
  const [first = name, ...rest] = name.split(' ');
  ctx.fillText(first, 0, y - lineHeight / 2);
  ctx.fillText(rest.join(' '), 0, y + lineHeight / 2);
}

/** A darker band at the very edge so the metal rim reads as sitting on top of the face. */
function drawEdgeBand(ctx: CanvasRenderingContext2D, centre: number, outer: number): void {
  const band = ctx.createRadialGradient(centre, centre, outer * 0.9, centre, centre, outer);
  band.addColorStop(0, 'rgba(0, 0, 0, 0)');
  band.addColorStop(1, 'rgba(0, 0, 0, 0.45)');
  ctx.fillStyle = band;
  ctx.beginPath();
  ctx.arc(centre, centre, outer, 0, TAU);
  ctx.fill();
}

/** The recess the 3D hub sits in. */
function drawHubWell(ctx: CanvasRenderingContext2D, centre: number, hubRadius: number): void {
  const well = ctx.createRadialGradient(centre, centre, 0, centre, centre, hubRadius);
  well.addColorStop(0, '#07070a');
  well.addColorStop(0.82, '#0c0d12');
  well.addColorStop(1, '#191a22');
  ctx.fillStyle = well;
  ctx.beginPath();
  ctx.arc(centre, centre, hubRadius, 0, TAU);
  ctx.fill();
}

function mix(fromHex: string, toHex: string, amount: number): string {
  const from = parseHex(fromHex);
  const to = parseHex(toHex);
  const channel = (a: number, b: number) => Math.round(a + (b - a) * amount);
  return `rgb(${channel(from[0], to[0])}, ${channel(from[1], to[1])}, ${channel(from[2], to[2])})`;
}

function parseHex(hex: string): [number, number, number] {
  const clean = hex.replace('#', '');
  const full =
    clean.length === 3
      ? clean
          .split('')
          .map((char) => char + char)
          .join('')
      : clean;
  return [
    Number.parseInt(full.slice(0, 2), 16) || 0,
    Number.parseInt(full.slice(2, 4), 16) || 0,
    Number.parseInt(full.slice(4, 6), 16) || 0,
  ];
}
