/**
 * Pure geometry and timing for the reveal wheel. No React, no Three.js, no randomness.
 *
 * This module answers exactly one question: given a colour the backend already chose, what
 * rotation must the wheel end at, and how does it get there over time? It never decides *which*
 * colour. `Math.random()` does not appear in this file and must never be added to it.
 *
 * Angle convention
 * ----------------
 * The wheel is a disc in the XY plane rotated about +Z, counter-clockwise positive on screen.
 * The pointer is fixed at 12 o'clock. Segment `i` (colourNumber − 1) is laid out clockwise from
 * the top, so its centre sits at local angle `π/2 − i·seg`. After rotating the disc by `R` that
 * centre is at `π/2 − i·seg + R`, which equals the pointer's `π/2` exactly when
 *
 *     R = i·seg + 2πk
 *
 * for any whole number of turns `k`. That identity is the whole landing mechanism, and
 * `spinMath.test.ts` checks it for every segment.
 */

export const TAU = Math.PI * 2;

/** Angular width of one segment. */
export function segmentSize(segmentCount: number): number {
  assertCount(segmentCount);
  return TAU / segmentCount;
}

/**
 * The exact rotation the wheel must finish at for `targetIndex` to sit under the pointer,
 * guaranteed to be greater than `currentRotation` by at least `extraTurns` full revolutions.
 *
 * The result is computed up front, once, and the animation is then tweened to it. The rotation is
 * never produced by a physics integration — a spring or inertia model overshoots and settles a
 * degree or two off-centre, which on a twenty-segment wheel looks like the pointer landed between
 * two colours. For an official draw that is not a cosmetic problem; it is the audience unable to
 * tell what was drawn.
 */
export function targetRotation(
  targetIndex: number,
  segmentCount: number,
  currentRotation: number,
  extraTurns: number,
): number {
  assertCount(segmentCount);
  if (!Number.isInteger(targetIndex) || targetIndex < 0 || targetIndex >= segmentCount) {
    throw new Error(`targetIndex ${targetIndex} is outside 0..${segmentCount - 1}`);
  }
  if (!Number.isFinite(currentRotation)) {
    throw new Error('currentRotation must be finite');
  }
  if (!Number.isInteger(extraTurns) || extraTurns < 0) {
    throw new Error('extraTurns must be a non-negative whole number');
  }

  const seg = segmentSize(segmentCount);
  const restAngle = targetIndex * seg;
  const turnsToClear = Math.floor((currentRotation - restAngle) / TAU) + 1;
  return restAngle + (turnsToClear + extraTurns) * TAU;
}

/**
 * Which segment is under the pointer at a given rotation. Used to verify a landing rather than to
 * produce one — if this ever disagrees with the target the animation has drifted.
 */
export function segmentUnderPointer(rotation: number, segmentCount: number): number {
  const seg = segmentSize(segmentCount);
  const normalised = ((rotation % TAU) + TAU) % TAU;
  return Math.round(normalised / seg) % segmentCount;
}

/** How far, in degrees, the nearest segment centre is from the pointer. Zero is a clean landing. */
export function alignmentErrorDegrees(rotation: number, segmentCount: number): number {
  const seg = segmentSize(segmentCount);
  const normalised = ((rotation % TAU) + TAU) % TAU;
  const offset = normalised - Math.round(normalised / seg) * seg;
  return Math.abs((offset * 180) / Math.PI);
}

/** Convenience: the colour number (1-based) under the pointer. */
export function colourNumberUnderPointer(rotation: number, segmentCount: number): number {
  return segmentUnderPointer(rotation, segmentCount) + 1;
}

// --- timing ----------------------------------------------------------------------------------

const RAMP_END = 0.1;
const HOLD_END = 0.32;

/**
 * Angular velocity shape over normalised time: a quick smooth spin-up, a stretch at full speed,
 * then a long cubic decay to a standstill.
 *
 * Progress is the *integral* of this, normalised, which is why the wheel can accelerate
 * convincingly and still arrive at a predetermined angle to the last decimal place.
 */
function velocity(t: number): number {
  if (t <= 0) return 0;
  if (t >= 1) return 0;
  if (t < RAMP_END) return Math.sin((t / RAMP_END) * (Math.PI / 2));
  if (t < HOLD_END) return 1;
  const u = (t - HOLD_END) / (1 - HOLD_END);
  return (1 - u) ** 3;
}

const LUT_SAMPLES = 2048;

/** Cumulative, normalised integral of `velocity`, sampled once at module load. */
const PROGRESS_LUT: readonly number[] = (() => {
  const raw = new Array<number>(LUT_SAMPLES + 1);
  raw[0] = 0;
  let total = 0;
  for (let i = 1; i <= LUT_SAMPLES; i++) {
    const a = velocity((i - 1) / LUT_SAMPLES);
    const b = velocity(i / LUT_SAMPLES);
    total += ((a + b) / 2) * (1 / LUT_SAMPLES);
    raw[i] = total;
  }
  return raw.map((value) => (total === 0 ? 0 : value / total));
})();

/**
 * Eased progress from 0 to 1. `spinProgress(0) === 0` and `spinProgress(1) === 1` exactly, so the
 * final frame lands on the target angle rather than near it.
 */
export function spinProgress(t: number): number {
  if (t <= 0) return 0;
  if (t >= 1) return 1;
  const scaled = t * LUT_SAMPLES;
  const index = Math.floor(scaled);
  const lower = PROGRESS_LUT[index] ?? 0;
  const upper = PROGRESS_LUT[index + 1] ?? 1;
  return lower + (upper - lower) * (scaled - index);
}

/** How long the settle wobble lasts, in seconds. */
export const SETTLE_DURATION = 0.55;

const SETTLE_AMPLITUDE = 0.0065;
const SETTLE_FREQUENCY_HZ = 4.2;
const SETTLE_DAMPING = 8;

/**
 * The little tick the pointer gives as the wheel comes to rest, as an additive offset applied
 * *after* the wheel has already reached its exact target.
 *
 * Keeping it separate from the main tween is what lets the wheel look mechanical without the
 * settle ever changing where it stopped: this returns exactly 0 at t = 0 and exactly 0 from
 * {@link SETTLE_DURATION} onwards, so the resting angle is untouched.
 */
export function settleOffset(secondsSinceStop: number): number {
  if (secondsSinceStop <= 0 || secondsSinceStop >= SETTLE_DURATION) return 0;
  const decay = Math.exp(-SETTLE_DAMPING * secondsSinceStop);
  return SETTLE_AMPLITUDE * decay * Math.sin(TAU * SETTLE_FREQUENCY_HZ * secondsSinceStop);
}

function assertCount(segmentCount: number): void {
  if (!Number.isInteger(segmentCount) || segmentCount < 2) {
    throw new Error(`segmentCount must be a whole number ≥ 2, got ${segmentCount}`);
  }
}
