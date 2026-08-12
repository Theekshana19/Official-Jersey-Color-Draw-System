import { describe, expect, it } from 'vitest';
import {
  TAU,
  alignmentErrorDegrees,
  colourNumberUnderPointer,
  segmentSize,
  segmentUnderPointer,
  settleOffset,
  SETTLE_DURATION,
  spinProgress,
  targetRotation,
} from './spinMath';

const SEGMENTS = 20;

describe('landing accuracy', () => {
  it('lands every one of the 20 segments exactly under the pointer', () => {
    for (let target = 0; target < SEGMENTS; target++) {
      const rotation = targetRotation(target, SEGMENTS, 0, 5);
      expect(segmentUnderPointer(rotation, SEGMENTS)).toBe(target);
      expect(alignmentErrorDegrees(rotation, SEGMENTS)).toBeLessThan(1e-9);
    }
  });

  it('lands exactly regardless of where the wheel was left by the previous spin', () => {
    const startingPoints = [0, 0.37, 1.9, TAU, TAU * 3.4, TAU * 12 + 0.001, 97.3];
    for (const start of startingPoints) {
      for (let target = 0; target < SEGMENTS; target++) {
        const rotation = targetRotation(target, SEGMENTS, start, 4);
        expect(segmentUnderPointer(rotation, SEGMENTS)).toBe(target);
        expect(alignmentErrorDegrees(rotation, SEGMENTS)).toBeLessThan(1e-9);
      }
    }
  });

  it('always rotates forwards, never backwards into the target', () => {
    for (const start of [0, 5.5, TAU * 7 - 0.0001, 1234.5]) {
      for (let target = 0; target < SEGMENTS; target++) {
        expect(targetRotation(target, SEGMENTS, start, 0)).toBeGreaterThan(start);
      }
    }
  });

  it('adds exactly the requested number of extra revolutions', () => {
    for (let turns = 0; turns <= 8; turns++) {
      const rotation = targetRotation(7, SEGMENTS, 0, turns);
      const revolutions = rotation / TAU;
      expect(revolutions).toBeGreaterThanOrEqual(turns);
      expect(revolutions).toBeLessThan(turns + 2);
    }
  });

  it('maps colour numbers to segments one-to-one', () => {
    for (let colourNumber = 1; colourNumber <= SEGMENTS; colourNumber++) {
      const rotation = targetRotation(colourNumber - 1, SEGMENTS, 0, 6);
      expect(colourNumberUnderPointer(rotation, SEGMENTS)).toBe(colourNumber);
    }
  });

  it('puts segment 0 at the pointer when the wheel is at rest', () => {
    expect(segmentUnderPointer(0, SEGMENTS)).toBe(0);
    expect(colourNumberUnderPointer(0, SEGMENTS)).toBe(1);
  });

  it('detects a mid-segment rotation as misaligned', () => {
    const halfSegment = segmentSize(SEGMENTS) / 2;
    expect(alignmentErrorDegrees(halfSegment, SEGMENTS)).toBeCloseTo(9, 6);
  });

  it('divides the circle evenly', () => {
    expect(segmentSize(SEGMENTS)).toBeCloseTo(TAU / 20, 12);
    expect((segmentSize(SEGMENTS) * 180) / Math.PI).toBeCloseTo(18, 12);
  });

  it('works for a colour set that is not 20 long', () => {
    for (const count of [2, 5, 12, 18, 19, 24, 32]) {
      for (let target = 0; target < count; target++) {
        const rotation = targetRotation(target, count, 3.3, 3);
        expect(segmentUnderPointer(rotation, count)).toBe(target);
        expect(alignmentErrorDegrees(rotation, count)).toBeLessThan(1e-9);
      }
    }
  });

  it('rejects nonsensical inputs instead of silently landing somewhere', () => {
    expect(() => targetRotation(-1, SEGMENTS, 0, 3)).toThrow();
    expect(() => targetRotation(20, SEGMENTS, 0, 3)).toThrow();
    expect(() => targetRotation(1.5, SEGMENTS, 0, 3)).toThrow();
    expect(() => targetRotation(0, SEGMENTS, Number.NaN, 3)).toThrow();
    expect(() => targetRotation(0, SEGMENTS, 0, -1)).toThrow();
    expect(() => targetRotation(0, 1, 0, 3)).toThrow();
  });
});

describe('spin timing', () => {
  it('starts at 0 and finishes at exactly 1', () => {
    expect(spinProgress(0)).toBe(0);
    expect(spinProgress(1)).toBe(1);
    expect(spinProgress(-5)).toBe(0);
    expect(spinProgress(9)).toBe(1);
  });

  it('never moves backwards', () => {
    let previous = -1;
    for (let i = 0; i <= 1000; i++) {
      const value = spinProgress(i / 1000);
      expect(value).toBeGreaterThanOrEqual(previous);
      previous = value;
    }
  });

  it('accelerates first, holds speed, then decelerates for a long tail', () => {
    const early = spinProgress(0.1) - spinProgress(0.05);
    const middle = spinProgress(0.3) - spinProgress(0.25);
    const late = spinProgress(0.98) - spinProgress(0.93);

    expect(early).toBeLessThan(middle);
    expect(late).toBeLessThan(early);
    expect(late).toBeGreaterThan(0);
  });

  it('spends most of the animation slowing down, which is where the suspense lives', () => {
    // Two thirds of the way through the elapsed time, well over two thirds of the
    // distance is already covered — the remaining travel is the slow crawl to the target.
    expect(spinProgress(0.66)).toBeGreaterThan(0.8);
  });

  it('settles without changing where the wheel stopped', () => {
    expect(settleOffset(0)).toBe(0);
    expect(settleOffset(SETTLE_DURATION)).toBe(0);
    expect(settleOffset(SETTLE_DURATION + 1)).toBe(0);
    expect(settleOffset(-1)).toBe(0);
  });

  it('keeps the settle wobble small enough never to cross into a neighbouring segment', () => {
    const halfSegmentDegrees = 9;
    for (let i = 0; i <= 200; i++) {
      const offsetDegrees = Math.abs((settleOffset((i / 200) * SETTLE_DURATION) * 180) / Math.PI);
      expect(offsetDegrees).toBeLessThan(halfSegmentDegrees);
      expect(offsetDegrees).toBeLessThan(0.5);
    }
  });

  it('still reports the correct segment during the settle wobble', () => {
    const target = 13;
    const rotation = targetRotation(target, SEGMENTS, 0, 5);
    for (let i = 0; i <= 100; i++) {
      const wobbled = rotation + settleOffset((i / 100) * SETTLE_DURATION);
      expect(segmentUnderPointer(wobbled, SEGMENTS)).toBe(target);
    }
  });
});
