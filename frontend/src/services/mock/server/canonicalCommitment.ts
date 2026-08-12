/**
 * TypeScript implementation of `RCC-COMMITMENT-V1`, byte-identical to the Java
 * `CommitmentDocument` in `backend/`. Specified in docs/01-verification.md §2.
 *
 * There are deliberately two implementations. The mock ceremony needs a real commitment hash to put
 * on the projector, and having a second implementation of the format — tested against the same
 * golden value as the Java one — is what proves the format is genuinely portable rather than
 * whatever one codebase happens to emit. A verifier at the event will be a third implementation.
 *
 * The Java version remains authoritative. This one must never diverge from it; if it does, the
 * golden test in `canonicalCommitment.test.ts` fails.
 */

export interface CommitmentAllocation {
  batchId: number;
  colourId: number;
}

export interface CommitmentFacts {
  drawId: string;
  eventId: number;
  /** Millisecond precision, UTC. */
  lockedAt: Date;
  algorithm: string;
  batchIds: number[];
  colourIds: number[];
  allocations: CommitmentAllocation[];
  /** 32 bytes, base64url, unpadded. Secret until the draw completes. */
  nonce: string;
}

export const COMMITMENT_FORMAT_VERSION = 'RCC-COMMITMENT-V1';
export const NONCE_BYTES = 32;

/** Nine lines joined with a single LF and no trailing newline. */
export function canonicalForm(facts: CommitmentFacts): string {
  const batches = [...facts.batchIds].sort((a, b) => a - b);
  const colours = [...facts.colourIds].sort((a, b) => a - b);
  const allocations = [...facts.allocations].sort((a, b) => a.batchId - b.batchId);

  return [
    COMMITMENT_FORMAT_VERSION,
    `drawId=${facts.drawId}`,
    `eventId=${facts.eventId}`,
    `lockedAt=${formatLockedAt(facts.lockedAt)}`,
    `algorithm=${facts.algorithm}`,
    `batches=${batches.join(',')}`,
    `colours=${colours.join(',')}`,
    `allocations=${allocations.map((a) => `${a.batchId}:${a.colourId}`).join(',')}`,
    `nonce=${facts.nonce}`,
  ].join('\n');
}

/**
 * `Date.toISOString()` already produces exactly `yyyy-MM-ddTHH:mm:ss.sssZ` — millisecond
 * precision, always UTC, always `Z` — which is the format the specification pins.
 */
function formatLockedAt(lockedAt: Date): string {
  return lockedAt.toISOString();
}

export async function sha256Hex(text: string): Promise<string> {
  const bytes = new TextEncoder().encode(text);
  const digest = await crypto.subtle.digest('SHA-256', bytes);
  return [...new Uint8Array(digest)].map((byte) => byte.toString(16).padStart(2, '0')).join('');
}

export async function commit(facts: CommitmentFacts): Promise<string> {
  return sha256Hex(canonicalForm(facts));
}

/** `8E91C4A7…73BD` — for a projector at the back of a hall. Verification uses all 64 characters. */
export function commitmentDisplay(hashHex: string): string {
  const upper = hashHex.toUpperCase();
  return `${upper.slice(0, 8)}…${upper.slice(-4)}`;
}

export function newNonce(): string {
  const bytes = new Uint8Array(NONCE_BYTES);
  crypto.getRandomValues(bytes);
  return base64UrlUnpadded(bytes);
}

function base64UrlUnpadded(bytes: Uint8Array): string {
  let binary = '';
  for (const byte of bytes) {
    binary += String.fromCharCode(byte);
  }
  return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}
