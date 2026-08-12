import { useEffect, useState } from 'react';

export interface FrameRateReading {
  current: number;
  lowest: number;
}

/**
 * Samples the browser's frame rate once a second.
 *
 * Present in the prototype on purpose: the open question this phase answers is whether a
 * twenty-segment 3D wheel holds a usable frame rate on the mid-range Android phones team leaders
 * will actually be holding. A number on screen while someone spins it on their own device answers
 * that far better than a desktop opinion.
 */
export function useFrameRate(): FrameRateReading {
  const [reading, setReading] = useState<FrameRateReading>({ current: 0, lowest: 0 });

  useEffect(() => {
    let frames = 0;
    let windowStart = performance.now();
    let handle = 0;
    let lowest = Number.POSITIVE_INFINITY;

    const tick = () => {
      frames += 1;
      const now = performance.now();
      const elapsed = now - windowStart;

      if (elapsed >= 1000) {
        const fps = Math.round((frames * 1000) / elapsed);
        // Ignore the first sample: it includes shader compilation and texture upload.
        if (lowest !== Number.POSITIVE_INFINITY || frames > 0) {
          lowest = lowest === Number.POSITIVE_INFINITY ? fps : Math.min(lowest, fps);
        }
        setReading({ current: fps, lowest: lowest === Number.POSITIVE_INFINITY ? fps : lowest });
        frames = 0;
        windowStart = now;
      }
      handle = requestAnimationFrame(tick);
    };

    handle = requestAnimationFrame(tick);
    return () => cancelAnimationFrame(handle);
  }, []);

  return reading;
}
