import type { JerseyColour } from '@/domain/jerseyColour';
import type {
  AttendanceStatus,
  DrawCategory,
  DrawStatus,
  EventStatus,
  ParticipationStatus,
  RevealMethod,
  RevealState,
} from '@/domain/draw';

/**
 * The seam between the UI and whatever is behind it.
 *
 * `MockDrawService` implements this today; `ApiDrawService` will implement it against Spring Boot
 * in Phase 3 with no change above this line. Every shape here matches docs/02-api-contract.md, so
 * the contract is not being invented twice.
 *
 * Two rules the implementation must honour, whichever it is:
 *
 * 1. **Nothing returned from this interface ever contains an unrevealed batch's colour.** Not for
 *    admins either. If a payload can carry a hidden allocation, it eventually will.
 * 2. **`reveal` is idempotent.** Calling it again returns the same colour, the same timestamp and
 *    the same method. It is never an error, because a leader whose phone dropped mid-spin has to
 *    be able to get back to their own result.
 */

/** Audience-safe ceremony phase for one batch on the public live screen. */
export type PublicLivePhase =
  | 'ABSENT'
  | 'AWAITING_LINK'
  | 'LINK_ISSUED'
  | 'CONNECTED'
  | 'WAITING'
  | 'READY'
  | 'SPINNING'
  | 'REVEALED'
  | 'OFFLINE';

export interface BatchSummary {
  id: number;
  batchYear: number;
  displayName: string;
  badgeInitials: string;
  participationStatus: ParticipationStatus;
  attendanceStatus: AttendanceStatus;
  teamLeaderName: string | null;
  badgeUrl?: string | null;
  /** Soft-active: inactive batches stay listed for admin but never enter ceremony. */
  active: boolean;
  /** Present only once this batch has actually revealed. */
  revealState: RevealState;
  /** Null until the committee assigns Senior/Junior. */
  drawCategory: DrawCategory | null;
  /** True once an access link has been issued for this batch. */
  linkIssued?: boolean;
  /** True while a team device is identified on the live socket. */
  connected?: boolean;
  /** Derived presence/draw phase when the backend provides it. */
  livePhase?: PublicLivePhase | null;
}

export interface DrawCounts {
  eligibleBatches: number;
  activeColours: number;
  ready: number;
  notReady: number;
  absent: number;
  allocated: number;
  revealed: number;
  pending: number;
  /** Presence counters — default to 0 when the backend has not yet shipped them. */
  linkIssued?: number;
  connected?: number;
  waiting?: number;
  spinning?: number;
  offline?: number;
}

export interface AdminOverview {
  eventName: string;
  publicDrawId: string;
  status: DrawStatus;
  counts: DrawCounts;
  /** Full 64-char hash once locked, else null. */
  commitmentHash: string | null;
  commitmentDisplay: string | null;
  lockedAt: string | null;
  ceremonyOpenedAt: string | null;
  completedAt: string | null;
  cancelledAt: string | null;
  cancellationReason: string | null;
  algorithm: string | null;
}

export interface ValidationRule {
  id: string;
  label: string;
  passed: boolean;
  detail?: string;
}

export interface ValidationReport {
  rules: ValidationRule[];
  eligibleBatchCount: number;
  activeColourCount: number;
  allocatableCount: number;
  unusedColourCount: number;
  canLock: boolean;
}

export interface LockResult {
  publicDrawId: string;
  status: DrawStatus;
  lockedAt: string;
  algorithm: string;
  allocatedCount: number;
  unusedColourCount: number;
  commitmentHash: string;
  commitmentDisplay: string;
}

export interface RevealResult {
  batchId: number;
  displayName: string;
  colour: JerseyColour;
  /** False when this reveal already happened — the client should replay, not re-announce. */
  firstReveal: boolean;
  revealedAt: string;
  method: RevealMethod;
}

export interface TeamState {
  batch: {
    id: number;
    displayName: string;
    badgeInitials: string;
  };
  publicDrawId: string;
  /** SENIOR / JUNIOR when the batch belongs to a category round. */
  category: DrawCategory | null;
  drawStatus: DrawStatus;
  attendanceStatus: AttendanceStatus;
  participationStatus: ParticipationStatus;
  canReveal: boolean;
  revealState: RevealState;
  /** Populated only once this batch has revealed. Null before that, for everyone. */
  colour: JerseyColour | null;
  revealedAt: string | null;
  method: RevealMethod | null;
  /** Every colour, so the wheel can be built before the reveal. Leaks nothing — the face is public. */
  wheelColours: JerseyColour[];
  /**
   * When set, this team's round is blocked on another category (e.g. Junior waiting on Senior).
   * Counts below are that earlier round's progress — never colours.
   */
  waitingForCategory: DrawCategory | null;
  waitingForRevealed: number;
  waitingForAllocated: number;
}

export interface PublicRevealedEntry {
  batchId: number;
  displayName: string;
  badgeInitials: string;
  colour: JerseyColour;
  revealedAt: string;
  method: RevealMethod;
}

/** One batch card on the public ceremony grid. Colour only when livePhase is REVEALED. */
export interface PublicBatchCard {
  batchId: number;
  displayName: string;
  badgeInitials: string;
  livePhase: PublicLivePhase;
  attendanceStatus: AttendanceStatus;
  linkIssued: boolean;
  connected: boolean;
  colour: JerseyColour | null;
  revealedAt: string | null;
  method: RevealMethod | null;
}

export interface PublicLiveState {
  eventName: string;
  publicDrawId: string;
  status: DrawStatus;
  counts: DrawCounts;
  commitmentDisplay: string | null;
  lockedAt: string | null;
  /** Revealed entries only. An unrevealed colour must not be one view-source away. */
  revealed: PublicRevealedEntry[];
  /** Batches currently mid-spin, so the projector can mirror the ceremony. No colours. */
  nowDrawing: Array<{ batchId: number; displayName: string; badgeInitials: string }>;
  /** Placeholders for the results wall: identity only, never the colour. */
  pending: Array<{ batchId: number; displayName: string; badgeInitials?: string }>;
  /**
   * Every eligible batch for this round with presence/phase. Empty when the backend has not
   * shipped the enriched field yet — the projector falls back to revealed/nowDrawing/pending.
   */
  batches: PublicBatchCard[];
}

/** One Senior/Junior round inside the ceremony-wide public live payload. */
export interface PublicRoundLive {
  category: DrawCategory;
  drawCode: string;
  roundOrder: number;
  /** e.g. "ROUND 01" — display-ready numbering from the server. */
  label: string;
  status: DrawStatus;
  live: PublicLiveState;
  waitingFor: DrawCategory | null;
}

/** Ceremony-wide public live snapshot from GET /api/public/events/{eventCode}/live. */
export interface PublicCeremonyLive {
  eventCode: string;
  eventName: string;
  eventStatus: EventStatus;
  activeCategory: DrawCategory | null;
  totalRevealed: number;
  totalAllocated: number;
  serverTime: string;
  rounds: PublicRoundLive[];
}

export interface BatchInput {
  id?: number;
  batchYear: number;
  displayName: string;
  teamLeaderName: string | null;
  participationStatus: ParticipationStatus;
}

export interface ColourInput {
  id?: number;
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

export interface ColourAdminView extends JerseyColour {
  active: boolean;
  displayOrder: number;
}

/**
 * Everything needed to check a completed draw independently, published only once it is COMPLETED.
 *
 * `canonicalForm` is the exact byte sequence that was hashed at lock time, so a third party can run
 * SHA-256 over it themselves rather than trusting `verified`.
 */
export interface VerificationPackage {
  canonicalFormVersion: string;
  drawCode: string;
  lockedAt: string;
  algorithm: string;
  allocations: Array<{ batchId: number; colourId: number }>;
  nonce: string;
  commitmentHash: string;
  canonicalForm: string;
  verified: boolean;
  summary: string;
}

/**
 * A freshly issued team access link.
 *
 * The token is returned exactly once, at the moment it is issued. The server stores only its SHA-256 hash,
 * so it cannot be looked up again — if it is lost, a new one is issued and the previous link stops working.
 * Callers must treat this as a secret: show it, let it be copied, and do not put it in persistent state.
 */
export interface TeamAccessLink {
  batchId: number;
  token: string;
  /** Relative path to open, e.g. `/draw/<token>`. */
  drawPath: string;
}

/** Whether live updates are flowing. Presentation only — a lost socket never blocks an official reveal. */
export type LiveConnectionState = 'CONNECTING' | 'CONNECTED' | 'RECONNECTING' | 'OFFLINE';

export type DrawLiveEventType =
  | 'DRAW_STATE_CHANGED'
  | 'TEAM_ATTENDANCE_CHANGED'
  | 'TEAM_LINK_ISSUED'
  | 'TEAM_CONNECTED'
  | 'TEAM_DISCONNECTED'
  | 'DRAW_LOCKED'
  | 'CEREMONY_OPENED'
  | 'TEAM_REVEAL_STARTED'
  | 'TEAM_REVEALED'
  | 'DRAW_COMPLETED'
  | 'DRAW_CANCELLED'
  | 'NEXT_ROUND_AVAILABLE'
  | 'CEREMONY_COMPLETED';

/**
 * A server-pushed notification that something already happened and was already committed.
 *
 * Receiving one authorises nothing. Commands go over authenticated REST, always — which is what makes a
 * lost, duplicated or out-of-order frame unable to affect the outcome of the ceremony.
 *
 * `payload` is deliberately loosely typed: consumers narrow it by `eventType`, and only the projector's
 * reveal queue actually reads it. Everything else treats an event as "go and re-read the truth".
 */
export interface DrawLiveEvent {
  eventId: string;
  drawCode: string;
  /** Present on event-scoped sockets so one connection can follow Senior then Junior. */
  eventCode?: string | null;
  category?: DrawCategory | null;
  roundOrder?: number | null;
  eventType: DrawLiveEventType;
  sequenceNumber: number;
  occurredAt: string;
  payload: Record<string, unknown> | null;
}

/** Payload of `TEAM_REVEALED`, the only event type that may carry a colour. */
export interface TeamRevealedPayload {
  batchId: number;
  displayName: string;
  badgeInitials: string;
  colour: JerseyColour;
  revealedAt: string;
  method: RevealMethod;
}

/** Payload of `TEAM_REVEAL_STARTED`. Identity only — there is no colour field to populate. */
export interface TeamRevealStartedPayload {
  batchId: number;
  displayName: string;
  badgeInitials: string;
}

// --- COMMITTEE_TEST_ONLY: fairness test ------------------------------------------------------------
// Temporary. Remove these three types and `runFairnessTest` below when the feature goes; see
// backend/draw-app/src/main/java/com/rcc/jerseydraw/committeetest/README.md.

/** One temporary batch→colour pair. Corresponds to no row in the database. */
export interface FairnessTestAssignment {
  batchId: number;
  batchYear: number;
  displayName: string;
  badgeInitials: string;
  badgeUrl: string | null;
  colour: JerseyColour;
}

/** Counted by the server from the engine's own output, not by this browser. */
export interface FairnessTestSummary {
  teams: number;
  coloursOffered: number;
  coloursUsed: number;
  uniqueAssignments: number;
  duplicateColours: number;
  unassignedTeams: number;
  validOneToOne: boolean;
}

export interface FairnessTestResult {
  runId: string;
  ranAt: string;
  algorithm: string;
  /** Always false. Present so this payload can never be mistaken for an official result. */
  official: boolean;
  summary: FairnessTestSummary;
  assignments: FairnessTestAssignment[];
  unusedColours: JerseyColour[];
}

/** Counts for one Senior/Junior round — never includes sealed colours. */
export interface CategoryCounts {
  eligible: number;
  ready: number;
  notReady: number;
  absent: number;
  allocated: number;
  revealed: number;
  pending: number;
}

export interface CeremonyRoundView {
  category: DrawCategory;
  drawCode: string;
  roundOrder: number;
  status: DrawStatus;
  counts: CategoryCounts;
  activeColours: number;
  commitmentHash: string | null;
  commitmentDisplay: string | null;
  algorithmVersion: string | null;
  lockedAt: string | null;
  startedAt: string | null;
  completedAt: string | null;
  canLock: boolean;
  canOpen: boolean;
  canComplete: boolean;
  membershipFrozen: boolean;
  /** Round that must finish first, or null when nothing blocks this one. */
  waitingFor: DrawCategory | null;
}

/** Event-level ceremony overview from GET /api/admin/events/overview. */
export interface EventOverview {
  eventCode: string;
  eventName: string;
  eventStatus: EventStatus;
  activeColours: number;
  uncategorisedEligibleBatches: number;
  rounds: CeremonyRoundView[];
  canLockSenior: boolean;
  canOpenSenior: boolean;
  canLockJunior: boolean;
  canOpenJunior: boolean;
  /** Both current rounds COMPLETED or CANCELLED — Start New is allowed. */
  canStartNew: boolean;
}

export interface NewCeremonyResult {
  series: number;
  seniorDrawCode: string;
  juniorDrawCode: string;
}

export interface DrawService {
  /**
   * Which implementation this is. The UI uses it only to hide rehearsal-only affordances such as
   * "reset"; it must never be used to change how the ceremony behaves.
   */
  readonly mode: 'api' | 'mock';

  // --- admin: overview and setup ---
  /** Pass `drawCode` for a specific Senior/Junior round; otherwise the configured default. */
  getAdminOverview(drawCode?: string): Promise<AdminOverview>;
  /** Both category rounds, derived event status, and canLock / canOpen flags. */
  getEventOverview(): Promise<EventOverview>;
  listBatches(): Promise<BatchSummary[]>;
  saveBatch(input: BatchInput): Promise<void>;
  deactivateBatch(batchId: number): Promise<void>;
  reactivateBatch(batchId: number): Promise<void>;
  /** Creates any missing years in range (reactives inactive). Returns how many were created. */
  ensureBatchYears(fromYear: number, toYear: number, seniorThroughYear?: number): Promise<number>;
  setParticipation(batchId: number, status: ParticipationStatus, drawCode?: string): Promise<void>;
  setAttendance(batchId: number, status: AttendanceStatus, drawCode?: string): Promise<void>;
  setBatchCategory(batchId: number, category: DrawCategory): Promise<void>;
  setBatchCategoryRange(fromYear: number, toYear: number, category: DrawCategory): Promise<number>;
  listColours(): Promise<ColourAdminView[]>;
  saveColour(input: ColourInput): Promise<void>;
  getValidation(drawCode?: string): Promise<ValidationReport>;

  // --- admin: lifecycle ---
  markReadyForDraw(drawCode?: string): Promise<void>;
  returnToDraft(drawCode?: string): Promise<void>;
  lockDraw(idempotencyKey: string, drawCode?: string): Promise<LockResult>;
  openCeremony(drawCode?: string): Promise<void>;
  completeDraw(drawCode?: string): Promise<void>;
  /**
   * Aborts a non-terminal round (DRAFT through LIVE). Allocations/commitment stay archived.
   * Requires a non-blank reason. After both rounds are COMPLETED or CANCELLED, {@link #startNewCeremony}
   * is available.
   */
  cancelDraw(drawCode: string, reason: string): Promise<void>;
  /** After both rounds complete or cancel: new DRAFT Senior+Junior pair. */
  startNewCeremony(): Promise<NewCeremonyResult>;

  // --- team ---
  getTeamState(token: string): Promise<TeamState>;
  markReady(token: string): Promise<void>;

  /**
   * Releases this team's own allocation. Idempotent: the first call fixes the result permanently and
   * moves the batch to `REVEALING`; later calls return the identical colour, timestamp and method with
   * `firstReveal: false`, and are never an error.
   *
   * Keyed by token rather than by batch id, so there is no parameter that could name another team's
   * batch. See docs/03-contract-deviations.md §2.
   */
  revealForToken(token: string): Promise<RevealResult>;

  /** Moves `REVEALING` to `REVEALED`, which is what publishes the result to the projector. */
  completeRevealForToken(token: string): Promise<void>;

  /**
   * Admin / ceremony host: releases the allocation so the wheel can land on it (`REVEALING`).
   * Does not publish to the projector — call {@link completeRevealOnBehalf} after the animation.
   */
  revealOnBehalf(batchId: number, drawCode?: string): Promise<RevealResult>;

  /** Publishes a released admin/ceremony reveal to the projector (`REVEALED`). */
  completeRevealOnBehalf(batchId: number, drawCode?: string): Promise<void>;

  // --- public ---
  getPublicLive(): Promise<PublicLiveState>;
  /** Ceremony-wide public live state (Senior + Junior) for the projector. */
  getPublicCeremony(): Promise<PublicCeremonyLive>;

  /**
   * The published verification package, or null while the draw is still running.
   *
   * Contains the released nonce and the exact canonical bytes that were hashed, so the projector can show
   * that the draw verifies and anyone can recompute it themselves.
   */
  getVerificationPackage(): Promise<VerificationPackage | null>;

  /**
   * Notifies when draw state may have changed, so views can re-read.
   *
   * `MockDrawService` fires this from a `BroadcastChannel` when another tab writes; `ApiDrawService` polls.
   * Phase 5 replaces the polling with a WebSocket, and no component changes, because neither knows which
   * it is subscribed to.
   */
  subscribe(listener: () => void): () => void;

  /**
   * Subscribes to the live events themselves, for the one consumer that needs more than "something
   * changed": the projector, which queues spotlight animations per revealed team.
   *
   * Only in-order events arrive here. A duplicate is dropped and a gap triggers a REST resynchronisation
   * instead, so a consumer never has to reason about whether it missed something.
   */
  subscribeToEvents(listener: (event: DrawLiveEvent) => void): () => void;

  /**
   * Observes the live connection. Purely for showing a connection indicator — losing the socket must never
   * block a reveal, because REST is what performs one.
   */
  subscribeToConnection(listener: (state: LiveConnectionState) => void): () => void;

  /**
   * Attaches a team token to the live connection so the server can attribute it to a batch and the admin can
   * see which leaders are actually on the system. Optional; the stream works without it.
   */
  identifyTeam(token: string): void;

  /**
   * Issues a team access link for the batch's category round. Pass `drawCode` when known (Senior/Junior
   * round); otherwise the configured default draw is used.
   */
  issueTeamAccess(batchId: number, drawCode?: string): Promise<TeamAccessLink>;

  /**
   * Rehearsal helper: rewind to a freshly seeded DRAFT draw. Only meaningful in mock mode; the API
   * implementation refuses. Guard calls with `mode === 'mock'`.
   */
  resetToSeed(): Promise<void>;

  /**
   * COMMITTEE_TEST_ONLY. Runs the backend's production allocation engine once and returns a temporary
   * mapping that is not stored anywhere. Safe to call repeatedly; it cannot affect the official draw.
   *
   * Only the API implementation can honour this, and deliberately so: the point of the exercise is that
   * the committee watches the same engine the real ceremony uses, so there is no mock shuffle to fall
   * back on. `MockDrawService` refuses.
   */
  runFairnessTest(drawCode?: string): Promise<FairnessTestResult>;
}
