import { describe, expect, it } from 'vitest';
import {
  canonicalForm,
  commit,
  commitmentDisplay,
  newNonce,
  NONCE_BYTES,
} from './canonicalCommitment';

/**
 * The same worked example and the same golden hash as the Java `CommitmentServiceTest`, which in
 * turn was validated against GNU coreutils `sha256sum`. Three independent implementations agreeing
 * on the same 64 characters is what makes the published commitment verifiable by someone who
 * trusts none of them.
 */
const GOLDEN_HASH = 'e713886c825c02f91c6ec099e9cf0f6bd90c3def79b4853d36f394b7d2ee9e89';

const ZERO_NONCE = 'A'.repeat(43);

const EXAMPLE = {
  drawId: 'RCC-2026-001',
  eventId: 1,
  lockedAt: new Date('2026-08-10T18:00:03.412Z'),
  algorithm: 'RCC_SECURE_SHUFFLE_V1',
  batchIds: [1, 2, 3],
  colourIds: [10, 20, 30, 40],
  allocations: [
    { batchId: 1, colourId: 30 },
    { batchId: 2, colourId: 10 },
    { batchId: 3, colourId: 40 },
  ],
  nonce: ZERO_NONCE,
};

describe('RCC-COMMITMENT-V1', () => {
  it('produces the byte-exact canonical form', () => {
    const expected = [
      'RCC-COMMITMENT-V1',
      'drawId=RCC-2026-001',
      'eventId=1',
      'lockedAt=2026-08-10T18:00:03.412Z',
      'algorithm=RCC_SECURE_SHUFFLE_V1',
      'batches=1,2,3',
      'colours=10,20,30,40',
      'allocations=1:30,2:10,3:40',
      `nonce=${ZERO_NONCE}`,
    ].join('\n');

    const actual = canonicalForm(EXAMPLE);

    expect(actual).toBe(expected);
    expect(new TextEncoder().encode(actual).length).toBe(224);
    expect(actual.endsWith('\n')).toBe(false);
    expect(actual).not.toContain('\r');
  });

  it('agrees with the Java implementation and with sha256sum', async () => {
    await expect(commit(EXAMPLE)).resolves.toBe(GOLDEN_HASH);
  });

  it('is order independent, so a verifier holding the same facts reproduces the hash', async () => {
    const scrambled = {
      ...EXAMPLE,
      batchIds: [3, 1, 2],
      colourIds: [40, 10, 30, 20],
      allocations: [
        { batchId: 3, colourId: 40 },
        { batchId: 1, colourId: 30 },
        { batchId: 2, colourId: 10 },
      ],
    };

    await expect(commit(scrambled)).resolves.toBe(GOLDEN_HASH);
  });

  it('changes when any committed fact changes', async () => {
    const variants = [
      { ...EXAMPLE, drawId: 'RCC-2026-002' },
      { ...EXAMPLE, eventId: 2 },
      { ...EXAMPLE, lockedAt: new Date('2026-08-10T18:00:03.413Z') },
      { ...EXAMPLE, algorithm: 'RCC_SECURE_SHUFFLE_V2' },
      { ...EXAMPLE, colourIds: [10, 30, 40, 50] },
      { ...EXAMPLE, nonce: 'B'.repeat(43) },
      {
        ...EXAMPLE,
        allocations: [
          { batchId: 1, colourId: 10 },
          { batchId: 2, colourId: 30 },
          { batchId: 3, colourId: 40 },
        ],
      },
    ];

    for (const variant of variants) {
      await expect(commit(variant)).resolves.not.toBe(GOLDEN_HASH);
    }
  });

  it('abbreviates for display without losing the full hash', () => {
    expect(commitmentDisplay(GOLDEN_HASH)).toBe('E713886C…9E89');
  });

  it('generates unpadded 32-byte base64url nonces', () => {
    const seen = new Set<string>();
    for (let i = 0; i < 500; i++) {
      const nonce = newNonce();
      expect(nonce).toHaveLength(43);
      expect(nonce).not.toContain('=');
      expect(nonce).toMatch(/^[A-Za-z0-9_-]+$/);
      expect(seen.has(nonce)).toBe(false);
      seen.add(nonce);
    }
    expect(NONCE_BYTES).toBe(32);
  });
});
