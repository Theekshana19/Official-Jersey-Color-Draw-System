import { existsSync, readFileSync, statSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';

/**
 * The twenty official design files, checked on disk.
 *
 * The backend owns the mapping — design number, name, hexes and artwork URL are columns of one row, proven by
 * `JerseyArtworkMappingTest`. What that cannot check is whether the file a URL points at actually exists in
 * this project, because the images live in the frontend's `public/` directory. A missing file would not fail
 * any backend test; it would show up as a broken image on a projector in front of an audience.
 *
 * So this test walks the filesystem. It deliberately does not contain a list of expected colours: duplicating
 * the names here would create the second source of truth the whole design exists to avoid.
 */

const JERSEY_DIR = resolve(__dirname, '../../public/jerseys');

/** The path the backend stores, turned into a path on disk. */
function fileFor(designNumber: number): string {
  return resolve(JERSEY_DIR, `jersey-${String(designNumber).padStart(2, '0')}.jpeg`);
}

describe('official jersey artwork files', () => {
  it('has exactly one file per design, 01 through 20', () => {
    const missing: string[] = [];
    for (let design = 1; design <= 20; design += 1) {
      if (!existsSync(fileFor(design))) {
        missing.push(`jersey-${String(design).padStart(2, '0')}.jpeg`);
      }
    }
    // Named individually so a failure says which sheet to go and find.
    expect(missing, `missing official artwork: ${missing.join(', ')}`).toEqual([]);
  });

  it('serves real JPEG data, not a placeholder or an empty file', () => {
    for (let design = 1; design <= 20; design += 1) {
      const path = fileFor(design);
      const size = statSync(path).size;
      // The supplied sheets are 190-300 kB; anything tiny would be a stub that slipped in.
      expect(size, `jersey-${design} is suspiciously small`).toBeGreaterThan(50_000);

      // JPEG magic number, so a renamed PNG or an HTML error page cannot pass as artwork.
      const header = readFileSync(path).subarray(0, 3);
      expect([...header], `jersey-${design} is not JPEG data`).toEqual([0xff, 0xd8, 0xff]);
    }
  });

  it('has twenty distinct files, so no design shares another design\'s artwork', () => {
    const sizes = new Map<number, number[]>();
    for (let design = 1; design <= 20; design += 1) {
      const size = statSync(fileFor(design)).size;
      sizes.set(size, [...(sizes.get(size) ?? []), design]);
    }
    // Two designs with byte-identical files would mean one sheet was saved twice under different names —
    // exactly the duplication that would make the draw show the wrong jersey.
    const shared = [...sizes.entries()].filter(([, designs]) => designs.length > 1);
    expect(shared, `designs sharing a file size: ${JSON.stringify(shared)}`).toEqual([]);
  });
});
