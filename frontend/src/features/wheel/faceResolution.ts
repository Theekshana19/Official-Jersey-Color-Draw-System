/**
 * Kept in its own module, free of any Three.js import, so a page can decide the wheel's texture
 * resolution without pulling the 3D engine into its bundle. The wheel itself is loaded lazily; if
 * this lived alongside the texture builder, importing it would defeat that.
 */

/**
 * Resolution matched to the device. A 2048px face is 16 MB of texture memory; on a mid-range phone
 * that is worth avoiding, and at phone screen sizes 1024px is indistinguishable.
 */
export function preferredFaceResolution(): number {
  if (typeof window === 'undefined') return 1024;
  const shortEdge = Math.min(window.innerWidth, window.innerHeight);
  return shortEdge < 700 ? 1024 : 2048;
}
