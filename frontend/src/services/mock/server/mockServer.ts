import { DEVELOPMENT_COLOURS } from '@/domain/jerseyColour';
import type {
  AttendanceStatus,
  DrawStatus,
  ParticipationStatus,
  RevealMethod,
  RevealState,
} from '@/domain/draw';
import { commit, commitmentDisplay, newNonce } from './canonicalCommitment';

/**
 * The stand-in backend for Phase 2.
 *
 * This module plays the part of Spring Boot plus MSSQL plus the WebSocket, so the whole ceremony can
 * be rehearsed on one laptop across three browser tabs. `localStorage` is the database and
 * `BroadcastChannel` is the live feed.
 *
 * ## Honest limitation
 *
 * In the real system the allocation table lives in SQL Server and is never sent to a client until
 * that client's batch reveals. Here it necessarily sits in the browser's own storage, so anyone with
 * devtools can read it. **That is not a secrecy bug to be patched — it is the reason the allocation
 * moves to Spring Boot in Phase 3.**
 *
 * What this module can and does enforce is the boundary that will still matter afterwards: every
 * value that leaves through `DrawService` is filtered, so no unrevealed colour ever reaches a
 * component, a prop, React state, or the rendered DOM. Only files under `services/mock/server/` may
 * touch the raw rows; everything above `MockDrawService` sees redacted views. When
 * `ApiDrawService` replaces this, that boundary becomes a genuine network boundary and the UI does
 * not change.
 */

const STORAGE_KEY = 'rcc-legends-draw-mock-v1';
const CHANNEL_NAME = 'rcc-legends-draw-mock';

/** Mirrors `DrawAllocationEngine.ALGORITHM_VERSION`. The Java engine remains authoritative. */
const ALGORITHM = 'RCC_SECURE_SHUFFLE_V1';

const EVENT_ID = 1;
const EVENT_NAME = 'RCC Legends Cricket League 2026';
const PUBLIC_DRAW_ID = 'RCC-2026-001';

export interface BatchRow {
  id: number;
  batchYear: number;
  displayName: string;
  teamLeaderName: string | null;
  participationStatus: ParticipationStatus;
  attendanceStatus: AttendanceStatus;
  accessToken: string;
  active: boolean;
}

export interface ColourRow {
  id: number;
  colourNumber: number;
  name: string;
  primaryHex: string;
  secondaryHex: string;
  accentHex: string;
  frontImageUrl: string | null;
  backImageUrl: string | null;
  active: boolean;
  displayOrder: number;
}

export interface AllocationRow {
  batchId: number;
  /** Secret until this batch's `revealState` reaches `REVEALING`. */
  colourId: number;
  revealState: RevealState;
  revealedAt: string | null;
  method: RevealMethod | null;
}

export interface ParticipantRow {
  batchId: number;
  snapshotDisplayName: string;
  snapshotBatchYear: number;
}

export interface DrawRow {
  publicDrawId: string;
  status: DrawStatus;
  algorithm: string | null;
  lockedAt: string | null;
  ceremonyOpenedAt: string | null;
  completedAt: string | null;
  cancelledAt: string | null;
  cancellationReason: string | null;
  commitmentHash: string | null;
  /** Secret until the draw completes. Never returned by the service before then. */
  nonce: string | null;
}

export interface MockDatabase {
  schema: 1;
  event: { id: number; name: string; season: number };
  draw: DrawRow;
  batches: BatchRow[];
  colours: ColourRow[];
  participants: ParticipantRow[];
  allocations: AllocationRow[];
}

// --- seed -------------------------------------------------------------------------------------

const BATCH_YEARS = [
  1995, 1997, 1998, 1999, 2000, 2002, 2004, 2005, 2007, 2009, 2010, 2012, 2014, 2015, 2016, 2017,
  2018, 2020, 2022, 2025,
];

/**
 * Seeded attendance: 17 ready, 2 not ready, 1 absent.
 *
 * Deliberately uses all three states rather than lumping the stragglers together, because the whole
 * point of the readiness screen is that none of them affect the allocation.
 */
const NOT_READY_YEARS = new Set([1998, 2022]);
const ABSENT_YEARS = new Set([2017]);

export function createSeed(): MockDatabase {
  return {
    schema: 1,
    event: { id: EVENT_ID, name: EVENT_NAME, season: 2026 },
    draw: {
      publicDrawId: PUBLIC_DRAW_ID,
      status: 'DRAFT',
      algorithm: null,
      lockedAt: null,
      ceremonyOpenedAt: null,
      completedAt: null,
      cancelledAt: null,
      cancellationReason: null,
      commitmentHash: null,
      nonce: null,
    },
    batches: BATCH_YEARS.map((batchYear, index) => ({
      id: index + 1,
      batchYear,
      displayName: `${batchYear} A/L`,
      teamLeaderName: null,
      participationStatus: 'ELIGIBLE' as ParticipationStatus,
      attendanceStatus: NOT_READY_YEARS.has(batchYear)
        ? ('NOT_READY' as AttendanceStatus)
        : ABSENT_YEARS.has(batchYear)
          ? ('ABSENT' as AttendanceStatus)
          : ('READY' as AttendanceStatus),
      // Stands in for the 32-byte server-side token behind each leader's QR code.
      accessToken: mockToken(),
      active: true,
    })),
    colours: DEVELOPMENT_COLOURS.map((colour, index) => ({
      ...colour,
      active: true,
      displayOrder: index + 1,
    })),
    participants: [],
    allocations: [],
  };
}

function mockToken(): string {
  const bytes = new Uint8Array(16);
  crypto.getRandomValues(bytes);
  return [...bytes].map((byte) => byte.toString(16).padStart(2, '0')).join('');
}

// --- storage ----------------------------------------------------------------------------------

interface Storage {
  read(): string | null;
  write(value: string): void;
}

function createStorage(): Storage {
  try {
    if (typeof localStorage !== 'undefined') {
      const probe = '__rcc_probe__';
      localStorage.setItem(probe, '1');
      localStorage.removeItem(probe);
      return {
        read: () => localStorage.getItem(STORAGE_KEY),
        write: (value) => localStorage.setItem(STORAGE_KEY, value),
      };
    }
  } catch {
    // Private browsing, or a test runner with no DOM. Fall through to memory.
  }
  let memory: string | null = null;
  return {
    read: () => memory,
    write: (value) => {
      memory = value;
    },
  };
}

const storage = createStorage();
const listeners = new Set<() => void>();

// Browser only. Node also exposes BroadcastChannel, but an open channel there keeps the event loop
// alive and would hang the test runner, and cross-tab sync is meaningless outside a browser.
const channel: BroadcastChannel | null =
  typeof window !== 'undefined' && typeof BroadcastChannel !== 'undefined'
    ? new BroadcastChannel(CHANNEL_NAME)
    : null;

if (channel) {
  channel.onmessage = () => notifyLocal();
}

if (typeof window !== 'undefined') {
  // Fallback for browsers or contexts without BroadcastChannel.
  window.addEventListener('storage', (event) => {
    if (event.key === STORAGE_KEY) notifyLocal();
  });
}

function notifyLocal(): void {
  for (const listener of [...listeners]) listener();
}

function broadcast(): void {
  notifyLocal();
  channel?.postMessage({ at: Date.now() });
}

export function subscribe(listener: () => void): () => void {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

export function read(): MockDatabase {
  const raw = storage.read();
  if (!raw) {
    const seeded = createSeed();
    storage.write(JSON.stringify(seeded));
    return seeded;
  }
  try {
    const parsed = JSON.parse(raw) as MockDatabase;
    if (parsed.schema !== 1) throw new Error('schema mismatch');
    return parsed;
  } catch {
    const seeded = createSeed();
    storage.write(JSON.stringify(seeded));
    return seeded;
  }
}

function write(database: MockDatabase): void {
  storage.write(JSON.stringify(database));
  broadcast();
}

/** Read, mutate, persist, broadcast. Stands in for one database transaction. */
export function transact<T>(mutate: (database: MockDatabase) => T): T {
  const database = read();
  const result = mutate(database);
  write(database);
  return result;
}

export function resetToSeed(): void {
  write(createSeed());
}

// --- errors -----------------------------------------------------------------------------------

export class MockApiError extends Error {
  constructor(
    readonly code: string,
    message: string,
  ) {
    super(message);
    this.name = 'MockApiError';
  }
}

// --- derived facts ----------------------------------------------------------------------------

export function eligibleBatches(database: MockDatabase): BatchRow[] {
  return database.batches
    .filter((batch) => batch.active && batch.participationStatus === 'ELIGIBLE')
    .sort((a, b) => a.batchYear - b.batchYear);
}

export function activeColours(database: MockDatabase): ColourRow[] {
  return database.colours
    .filter((colour) => colour.active)
    .sort((a, b) => a.displayOrder - b.displayOrder || a.colourNumber - b.colourNumber);
}

export function allocationFor(database: MockDatabase, batchId: number): AllocationRow | undefined {
  return database.allocations.find((allocation) => allocation.batchId === batchId);
}

export function revealStateFor(database: MockDatabase, batchId: number): RevealState {
  return allocationFor(database, batchId)?.revealState ?? 'UNREVEALED';
}

export function colourById(database: MockDatabase, colourId: number): ColourRow {
  const colour = database.colours.find((candidate) => candidate.id === colourId);
  if (!colour) throw new MockApiError('COLOUR_MISSING', `No colour with id ${colourId}`);
  return colour;
}

export function batchById(database: MockDatabase, batchId: number): BatchRow {
  const batch = database.batches.find((candidate) => candidate.id === batchId);
  if (!batch) throw new MockApiError('BATCH_MISSING', `No batch with id ${batchId}`);
  return batch;
}

// --- validation -------------------------------------------------------------------------------

export interface RuleResult {
  id: string;
  label: string;
  passed: boolean;
  detail?: string;
}

/** The `V-*` rules from docs/00-domain-model.md §6, minus the ones that need a database. */
export function validate(database: MockDatabase): RuleResult[] {
  const batches = eligibleBatches(database);
  const colours = activeColours(database);

  const duplicateNumbers = colours
    .map((colour) => colour.colourNumber)
    .filter((number, index, all) => all.indexOf(number) !== index);

  const badHex = colours.filter(
    (colour) =>
      !isHex(colour.primaryHex) || !isHex(colour.secondaryHex) || !isHex(colour.accentHex),
  );

  const rules: RuleResult[] = [
    {
      id: 'V-1',
      label: 'At least one eligible batch',
      passed: batches.length > 0,
      detail: `${batches.length} eligible`,
    },
    {
      id: 'V-2',
      label: 'Eligible batches ≤ active colours',
      passed: batches.length > 0 && batches.length <= colours.length,
      detail: `${batches.length} batches, ${colours.length} colours`,
    },
    {
      id: 'V-4',
      label: 'Colour slot numbers are unique',
      passed: duplicateNumbers.length === 0,
      ...(duplicateNumbers.length > 0
        ? { detail: `duplicated: ${[...new Set(duplicateNumbers)].join(', ')}` }
        : {}),
    },
    {
      id: 'V-5',
      label: 'Colour values are valid hex',
      passed: badHex.length === 0,
      ...(badHex.length > 0 ? { detail: badHex.map((colour) => colour.name).join(', ') } : {}),
    },
    {
      id: 'V-7',
      label: 'No other draw in progress',
      passed: database.draw.status === 'DRAFT' || database.draw.status === 'READY_FOR_DRAW',
      detail: database.draw.status,
    },
  ];

  return rules;
}

function isHex(value: string): boolean {
  return /^#[0-9a-fA-F]{6}$/.test(value);
}

export function canLock(database: MockDatabase): boolean {
  return validate(database).every((rule) => rule.passed);
}

// --- allocation -------------------------------------------------------------------------------

/**
 * Unbiased integer in `[0, boundExclusive)` from the platform CSPRNG, by rejection sampling.
 *
 * The real allocation is performed by the Java engine with `SecureRandom`; this exists so the mock
 * ceremony behaves like the real one rather than reaching for `Math.random()`, which must never
 * decide anything in this product.
 */
function secureRandomInt(boundExclusive: number): number {
  if (boundExclusive <= 0) throw new Error('bound must be positive');
  const limit = Math.floor(0x1_0000_0000 / boundExclusive) * boundExclusive;
  const buffer = new Uint32Array(1);
  let value: number;
  do {
    crypto.getRandomValues(buffer);
    value = buffer[0] ?? 0;
  } while (value >= limit);
  return value % boundExclusive;
}

/** Fisher–Yates, matching `DrawAllocationEngine`: bound is `i + 1`, never `length`. */
function shuffled<T>(values: readonly T[]): T[] {
  const result = [...values];
  for (let i = result.length - 1; i > 0; i--) {
    const j = secureRandomInt(i + 1);
    const swap = result[i]!;
    result[i] = result[j]!;
    result[j] = swap;
  }
  return result;
}

export interface LockOutcome {
  lockedAt: string;
  algorithm: string;
  allocatedCount: number;
  unusedColourCount: number;
  commitmentHash: string;
  commitmentDisplay: string;
}

/**
 * The official randomisation moment. Everything here happens in one write, exactly once.
 *
 * Attendance is not consulted. Every eligible batch is allocated whether its leader is at the venue,
 * stuck in traffic, or never coming.
 */
export async function lockDraw(): Promise<LockOutcome> {
  const database = read();

  if (database.draw.status === 'LOCKED' || database.draw.status === 'LIVE') {
    throw new MockApiError('ALREADY_LOCKED', 'This draw has already been locked.');
  }
  if (!canLock(database)) {
    throw new MockApiError('VALIDATION_FAILED', 'The draw cannot be locked while validation fails.');
  }

  const batches = eligibleBatches(database);
  const colours = activeColours(database);
  if (batches.length > colours.length) {
    throw new MockApiError(
      'VALIDATION_FAILED',
      `${batches.length} eligible batches but only ${colours.length} active colours.`,
    );
  }

  const batchIds = batches.map((batch) => batch.id).sort((a, b) => a - b);
  const colourIds = colours.map((colour) => colour.id).sort((a, b) => a - b);
  const drawn = shuffled(colourIds);

  const allocations: AllocationRow[] = batchIds.map((batchId, index) => ({
    batchId,
    colourId: drawn[index]!,
    revealState: 'UNREVEALED',
    revealedAt: null,
    method: null,
  }));

  const lockedAtDate = new Date();
  const nonce = newNonce();
  const commitmentHash = await commit({
    drawId: database.draw.publicDrawId,
    eventId: database.event.id,
    lockedAt: lockedAtDate,
    algorithm: ALGORITHM,
    batchIds,
    colourIds,
    allocations: allocations.map(({ batchId, colourId }) => ({ batchId, colourId })),
    nonce,
  });

  return transact((db) => {
    db.draw.status = 'LOCKED';
    db.draw.algorithm = ALGORITHM;
    db.draw.lockedAt = lockedAtDate.toISOString();
    db.draw.commitmentHash = commitmentHash;
    db.draw.nonce = nonce;
    db.participants = batches.map((batch) => ({
      batchId: batch.id,
      snapshotDisplayName: batch.displayName,
      snapshotBatchYear: batch.batchYear,
    }));
    db.allocations = allocations;

    return {
      lockedAt: db.draw.lockedAt,
      algorithm: ALGORITHM,
      allocatedCount: allocations.length,
      unusedColourCount: colourIds.length - allocations.length,
      commitmentHash,
      commitmentDisplay: commitmentDisplay(commitmentHash),
    };
  });
}

// --- lifecycle --------------------------------------------------------------------------------

export function markReadyForDraw(): void {
  transact((db) => {
    if (db.draw.status !== 'DRAFT') {
      throw new MockApiError('BAD_STATE', `Cannot mark ready from ${db.draw.status}.`);
    }
    if (!canLock(db)) {
      throw new MockApiError('VALIDATION_FAILED', 'Validation is still failing.');
    }
    db.draw.status = 'READY_FOR_DRAW';
  });
}

export function returnToDraft(): void {
  transact((db) => {
    if (db.draw.status !== 'READY_FOR_DRAW') {
      throw new MockApiError('BAD_STATE', `Cannot return to draft from ${db.draw.status}.`);
    }
    db.draw.status = 'DRAFT';
  });
}

export function openCeremony(): void {
  transact((db) => {
    if (db.draw.status !== 'LOCKED') {
      throw new MockApiError('BAD_STATE', `Cannot open the ceremony from ${db.draw.status}.`);
    }
    db.draw.status = 'LIVE';
    db.draw.ceremonyOpenedAt = new Date().toISOString();
  });
}

export function completeDraw(): void {
  transact((db) => {
    if (db.draw.status !== 'LIVE') {
      throw new MockApiError('BAD_STATE', `Cannot complete from ${db.draw.status}.`);
    }
    const revealed = db.allocations.filter(
      (allocation) => allocation.revealState === 'REVEALED',
    ).length;
    if (db.allocations.length === 0 || revealed !== db.allocations.length) {
      throw new MockApiError(
        'NOT_ALL_REVEALED',
        `${revealed} of ${db.allocations.length} allocations revealed.`,
      );
    }
    db.draw.status = 'COMPLETED';
    db.draw.completedAt = new Date().toISOString();
  });
}

export function cancelDraw(reason: string): void {
  transact((db) => {
    if (db.draw.status === 'COMPLETED' || db.draw.status === 'CANCELLED') {
      throw new MockApiError('BAD_STATE', `Cannot cancel from ${db.draw.status}.`);
    }
    if (!reason.trim()) {
      throw new MockApiError('VALIDATION', 'A cancellation reason is required.');
    }
    db.draw.status = 'CANCELLED';
    db.draw.cancellationReason = reason.trim();
    db.draw.cancelledAt = new Date().toISOString();
  });
}

// --- reveal -----------------------------------------------------------------------------------

export interface RevealOutcome {
  batchId: number;
  colourId: number;
  firstReveal: boolean;
  revealedAt: string;
  method: RevealMethod;
}

/**
 * Idempotent. The first call fixes `revealedAt` and the method permanently; every later call returns
 * exactly the same facts.
 *
 * "One spin" protects the value, not the animation. A leader whose phone dropped mid-spin gets their
 * own result back and replays it — they are never locked out of it.
 */
export function reveal(batchId: number, method: RevealMethod): RevealOutcome {
  return transact((db) => {
    if (db.draw.status !== 'LIVE') {
      throw new MockApiError('DRAW_NOT_LIVE', 'The ceremony is not open.');
    }
    const allocation = allocationFor(db, batchId);
    if (!allocation) {
      throw new MockApiError('NO_ALLOCATION', `Batch ${batchId} has no allocation in this draw.`);
    }

    if (allocation.revealState === 'UNREVEALED') {
      const batch = batchById(db, batchId);
      if (method === 'LIVE_SPIN' && batch.attendanceStatus !== 'READY') {
        throw new MockApiError('TEAM_NOT_READY', `${batch.displayName} is not marked ready.`);
      }
      allocation.revealState = 'REVEALING';
      allocation.revealedAt = new Date().toISOString();
      allocation.method = method;
      return {
        batchId,
        colourId: allocation.colourId,
        firstReveal: true,
        revealedAt: allocation.revealedAt,
        method,
      };
    }

    return {
      batchId,
      colourId: allocation.colourId,
      firstReveal: false,
      revealedAt: allocation.revealedAt!,
      method: allocation.method!,
    };
  });
}

/** Publishes the result to the projector. Separate from `reveal` so the wall updates when the
 * animation finishes, not the instant the phone learned the answer. */
export function completeReveal(batchId: number): void {
  transact((db) => {
    const allocation = allocationFor(db, batchId);
    if (!allocation) {
      throw new MockApiError('NO_ALLOCATION', `Batch ${batchId} has no allocation.`);
    }
    if (allocation.revealState === 'UNREVEALED') {
      throw new MockApiError('NOT_REVEALING', 'This batch has not started revealing.');
    }
    allocation.revealState = 'REVEALED';
  });
}

// --- attendance and setup ---------------------------------------------------------------------

/**
 * Issues a fresh access token for a batch, invalidating whatever was issued before.
 *
 * The mock has to keep the plaintext because it has no server to hash against — which is precisely why the
 * real backend stores only a SHA-256 hash and this file is not the authority for anything.
 */
export function issueAccessToken(batchId: number): string {
  return transact((db) => {
    const batch = batchById(db, batchId);
    batch.accessToken = mockToken();
    return batch.accessToken;
  });
}

export function setAttendance(batchId: number, status: AttendanceStatus): void {
  transact((db) => {
    batchById(db, batchId).attendanceStatus = status;
  });
}

export function setParticipation(batchId: number, status: ParticipationStatus): void {
  transact((db) => {
    if (db.draw.status !== 'DRAFT' && db.draw.status !== 'READY_FOR_DRAW') {
      throw new MockApiError(
        'DRAW_IN_PROGRESS',
        'Participation cannot change once the draw is locked.',
      );
    }
    batchById(db, batchId).participationStatus = status;
    if (db.draw.status === 'READY_FOR_DRAW') db.draw.status = 'DRAFT';
  });
}

export function assertSetupEditable(database: MockDatabase): void {
  if (database.draw.status !== 'DRAFT' && database.draw.status !== 'READY_FOR_DRAW') {
    throw new MockApiError('DRAW_IN_PROGRESS', 'Setup is frozen once the draw is locked.');
  }
}

export { ALGORITHM, EVENT_NAME, PUBLIC_DRAW_ID };
