import type { JerseyColour } from '@/domain/jerseyColour';
import type {
  AttendanceStatus,
  DrawCategory,
  DrawStatus,
  ParticipationStatus,
  RevealMethod,
  RevealState,
} from '@/domain/draw';
import type {
  AdminOverview,
  BatchInput,
  BatchSummary,
  CategoryCounts,
  CeremonyRoundView,
  ColourAdminView,
  ColourInput,
  DrawCounts,
  DrawService,
  EventOverview,
  LockResult,
  NewCeremonyResult,
  PublicBatchCard,
  PublicCeremonyLive,
  PublicLivePhase,
  PublicLiveState,
  PublicRoundLive,
  RevealResult,
  TeamAccessLink,
  TeamState,
  ValidationReport,
  VerificationPackage,
  DrawLiveEvent,
  LiveConnectionState,
  // COMMITTEE_TEST_ONLY
  FairnessTestResult,
} from '../contracts/DrawService';
import { DrawEventStream } from './DrawEventStream';
import { DrawApiError } from './DrawApiError';
import { HttpClient } from './httpClient';

/**
 * The real implementation: every read and write goes to Spring Boot, which is the sole authority for
 * anything about a draw.
 *
 * Nothing here decides a colour. There is no allocation table, no remaining-colours pool, and no call to
 * `Math.random()` — a reveal is an HTTP POST whose response contains a colour the server fixed at lock
 * time. The wheel is then told to land on it.
 *
 * <h2>Where the transport stops</h2>
 *
 * This class is the boundary. Above it, components see the same `DrawService` shapes they saw against the
 * mock; below it, HTTP details and the Phase 3 endpoint names live and nowhere else. That is what let the
 * whole Phase 2 UI carry over unchanged.
 *
 * <h2>Live updates</h2>
 *
 * A single event-scoped WebSocket, shared by every mounted view, opened on the first subscription and closed
 * when the last one goes away. Projector, admin and team all ride the ceremony bus so Senior→Junior needs
 * no reconnect. Events are notifications: the projector's reveal queue is the only consumer that reads their
 * contents, and even it draws the results wall from the REST snapshot.
 *
 * A deliberately slow poll remains alongside as a backstop. It is not the mechanism — it is insurance against
 * the one failure a socket cannot report about itself, a connection that is neither closed nor delivering.
 */
export class ApiDrawService implements DrawService {
  readonly mode = 'api' as const;

  private readonly http: HttpClient;
  private readonly drawCode: string;
  private readonly eventCode: string;
  private readonly apiBaseUrl: string;
  /**
   * A slow backstop poll, not the primary mechanism.
   *
   * Ten times the old Phase 4 interval. It exists only for the failure mode a WebSocket cannot detect on its
   * own: a connection that is neither closed nor delivering, which happens with some proxies and captive
   * portals. Without it, that looks exactly like "nothing is happening".
   */
  private readonly safetyNetIntervalMs: number;

  private readonly listeners = new Set<() => void>();
  private readonly eventListeners = new Set<(event: DrawLiveEvent) => void>();
  private readonly connectionListeners = new Set<(state: LiveConnectionState) => void>();

  private stream: DrawEventStream | null = null;
  private safetyNetTimer: ReturnType<typeof setInterval> | null = null;
  private teamToken: string | null = null;

  constructor(
    http: HttpClient,
    drawCode: string,
    apiBaseUrl: string,
    safetyNetIntervalMs = 20_000,
    eventCode = 'RCC-LEGENDS-2026',
  ) {
    this.http = http;
    this.drawCode = drawCode;
    this.apiBaseUrl = apiBaseUrl;
    this.safetyNetIntervalMs = safetyNetIntervalMs;
    this.eventCode = eventCode;
  }

  private code(drawCode?: string): string {
    return drawCode ?? this.drawCode;
  }

  // --- admin ---

  async getAdminOverview(drawCode?: string): Promise<AdminOverview> {
    const response = await this.http.request<AdminOverviewResponse>(
      `/api/admin/draws/${encodeURIComponent(this.code(drawCode))}`, { admin: true });
    return toAdminOverview(response);
  }

  async getEventOverview(): Promise<EventOverview> {
    const response = await this.http.request<EventOverviewResponse>(
      '/api/admin/events/overview', { admin: true });
    return {
      eventCode: response.eventCode,
      eventName: response.eventName,
      eventStatus: response.eventStatus,
      activeColours: response.activeColours,
      uncategorisedEligibleBatches: response.uncategorisedEligibleBatches,
      rounds: response.rounds.map(toRoundView),
      canLockSenior: response.canLockSenior,
      canOpenSenior: response.canOpenSenior,
      canLockJunior: response.canLockJunior,
      canOpenJunior: response.canOpenJunior,
      canStartNew: response.canStartNew ?? false,
    };
  }

  async listBatches(): Promise<BatchSummary[]> {
    // Identity comes from the batch list (including drawCategory + active). Attendance / reveal come
    // from each category round's participants.
    const [batches, event] = await Promise.all([
      this.http.request<BatchResponse[]>('/api/admin/batches?includeInactive=true', { admin: true }),
      this.http.request<EventOverviewResponse>('/api/admin/events/overview', { admin: true }),
    ]);

    const roundCodes = event.rounds.map((round) => round.drawCode);
    const codes = roundCodes.length > 0 ? roundCodes : [this.drawCode];
    const overviews = await Promise.all(
      codes.map((code) =>
        this.http.request<AdminOverviewResponse>(
          `/api/admin/draws/${encodeURIComponent(code)}`, { admin: true }),
      ),
    );

    const participants = new Map<number, AdminParticipantResponse>();
    for (const overview of overviews) {
      for (const participant of overview.participants) {
        participants.set(participant.batchId, participant);
      }
    }

    return batches.map((batch) => {
      const participant = participants.get(batch.id);
      return {
        id: batch.id,
        batchYear: batch.batchYear,
        displayName: batch.displayName,
        badgeInitials: batch.badgeInitials,
        participationStatus: batch.eligibilityStatus,
        attendanceStatus: participant?.attendanceStatus ?? 'NOT_READY',
        teamLeaderName: batch.teamLeaderName,
        badgeUrl: batch.badgeUrl ?? null,
        active: batch.active ?? true,
        revealState: participant?.revealState ?? 'UNREVEALED',
        drawCategory: batch.drawCategory ?? participant?.category ?? null,
        linkIssued: participant?.linkIssued ?? false,
        connected: participant?.connected ?? false,
        livePhase: participant?.livePhase ?? null,
      };
    });
  }

  async saveBatch(input: BatchInput): Promise<void> {
    const body = {
      batchYear: input.batchYear,
      displayName: input.displayName,
      teamLeaderName: input.teamLeaderName,
      badgeUrl: null,
    };
    if (input.id != null) {
      await this.http.request<BatchResponse>(`/api/admin/batches/${input.id}`,
        { method: 'PUT', body, admin: true });
      this.notify();
      return;
    }
    await this.http.request<BatchResponse>('/api/admin/batches',
      { method: 'POST', body, admin: true });
    this.notify();
  }

  async deactivateBatch(batchId: number): Promise<void> {
    await this.http.request(`/api/admin/batches/${batchId}/deactivate`, {
      method: 'POST',
      admin: true,
    });
    this.notify();
  }

  async reactivateBatch(batchId: number): Promise<void> {
    await this.http.request(`/api/admin/batches/${batchId}/reactivate`, {
      method: 'POST',
      admin: true,
    });
    this.notify();
  }

  async ensureBatchYears(
    fromYear: number,
    toYear: number,
    seniorThroughYear?: number,
  ): Promise<number> {
    const result = await this.http.request<{ created: number; alreadyPresent: number }>(
      '/api/admin/batches/ensure-years',
      {
        method: 'POST',
        admin: true,
        body: { fromYear, toYear, seniorThroughYear: seniorThroughYear ?? null },
      },
    );
    this.notify();
    return result.created;
  }

  async startNewCeremony(): Promise<NewCeremonyResult> {
    const result = await this.http.request<{
      series: number;
      seniorDrawCode: string;
      juniorDrawCode: string;
    }>('/api/admin/events/start-new', { method: 'POST', admin: true });
    this.notify();
    return {
      series: result.series,
      seniorDrawCode: result.seniorDrawCode,
      juniorDrawCode: result.juniorDrawCode,
    };
  }

  async setParticipation(batchId: number, status: ParticipationStatus, drawCode?: string): Promise<void> {
    await this.http.request<AdminOverviewResponse>(
      `/api/admin/draws/${encodeURIComponent(this.code(drawCode))}/participants/${batchId}/eligibility`,
      { method: 'PUT', body: { eligibilityStatus: status }, admin: true });
    this.notify();
  }

  async setAttendance(batchId: number, status: AttendanceStatus, drawCode?: string): Promise<void> {
    await this.http.request<AdminOverviewResponse>(
      `/api/admin/draws/${encodeURIComponent(this.code(drawCode))}/participants/${batchId}/attendance`,
      { method: 'PUT', body: { attendanceStatus: status }, admin: true });
    this.notify();
  }

  async setBatchCategory(batchId: number, category: DrawCategory): Promise<void> {
    await this.http.request<BatchResponse>(`/api/admin/batches/${batchId}/category`, {
      method: 'PUT',
      body: { drawCategory: category },
      admin: true,
    });
    this.notify();
  }

  async setBatchCategoryRange(
    fromYear: number,
    toYear: number,
    category: DrawCategory,
  ): Promise<number> {
    const response = await this.http.request<{ batchesChanged: number }>(
      '/api/admin/batches/categories',
      {
        method: 'POST',
        body: { fromYear, toYear, drawCategory: category },
        admin: true,
      },
    );
    this.notify();
    return response.batchesChanged;
  }

  async listColours(): Promise<ColourAdminView[]> {
    const colours = await this.http.request<ColourResponse[]>('/api/admin/colours', { admin: true });
    return colours.map((colour) => ({
      id: colour.id,
      colourNumber: colour.colourNumber,
      name: colour.name,
      primaryHex: colour.primaryHex,
      secondaryHex: colour.secondaryHex,
      accentHex: colour.accentHex,
      frontImageUrl: colour.frontImageUrl,
      backImageUrl: colour.backImageUrl,
      active: colour.active,
      displayOrder: colour.displayOrder,
    }));
  }

  async saveColour(input: ColourInput): Promise<void> {
    const body = {
      slotNumber: input.colourNumber,
      name: input.name,
      primaryHex: input.primaryHex,
      secondaryHex: input.secondaryHex,
      accentHex: input.accentHex,
      frontArtworkUrl: input.frontImageUrl,
      backArtworkUrl: input.backImageUrl,
      active: input.active,
      displayOrder: input.displayOrder,
    };
    if (input.id != null) {
      await this.http.request<ColourResponse>(`/api/admin/colours/${input.id}`,
        { method: 'PUT', body, admin: true });
      return;
    }
    await this.http.request<ColourResponse>('/api/admin/colours',
      { method: 'POST', body, admin: true });
  }

  async getValidation(drawCode?: string): Promise<ValidationReport> {
    const report = await this.http.request<ValidationResponse>(
      `/api/admin/draws/${encodeURIComponent(this.code(drawCode))}/validation`, { admin: true });
    return {
      rules: report.rules.map((rule) => ({
        id: rule.id,
        label: rule.label,
        passed: rule.passed,
        ...(rule.detail ? { detail: rule.detail } : {}),
      })),
      eligibleBatchCount: report.eligibleBatchCount,
      activeColourCount: report.activeColourCount,
      allocatableCount: report.allocatableCount,
      unusedColourCount: report.unusedColourCount,
      canLock: report.canLock,
    };
  }

  // --- lifecycle ---

  async markReadyForDraw(drawCode?: string): Promise<void> {
    await this.http.request(`/api/admin/draws/${encodeURIComponent(this.code(drawCode))}/ready`,
      { method: 'POST', admin: true });
    this.notify();
  }

  async returnToDraft(drawCode?: string): Promise<void> {
    await this.http.request(`/api/admin/draws/${encodeURIComponent(this.code(drawCode))}/draft`,
      { method: 'POST', admin: true });
    this.notify();
  }

  /**
   * Triggers the official randomisation on the server and returns the redacted outcome.
   *
   * The response deliberately contains counts and the commitment hash and no colours whatsoever, so no
   * allocation table ever enters the admin browser. `idempotencyKey` is accepted for contract compatibility
   * but is not needed: the backend serialises on a row lock and a repeat lock returns the original result.
   */
  async lockDraw(_idempotencyKey: string, drawCode?: string): Promise<LockResult> {
    const outcome = await this.http.request<LockResponse>(
      `/api/admin/draws/${encodeURIComponent(this.code(drawCode))}/lock`,
      { method: 'POST', admin: true });
    this.notify();
    return {
      publicDrawId: outcome.drawCode,
      status: outcome.status,
      lockedAt: outcome.lockedAt,
      algorithm: outcome.algorithmVersion,
      allocatedCount: outcome.allocatedCount,
      unusedColourCount: outcome.unusedColourCount,
      commitmentHash: outcome.commitmentHash,
      commitmentDisplay: outcome.commitmentDisplay,
    };
  }

  async openCeremony(drawCode?: string): Promise<void> {
    await this.http.request(
      `/api/admin/draws/${encodeURIComponent(this.code(drawCode))}/open-ceremony`,
      { method: 'POST', admin: true });
    this.notify();
  }

  async completeDraw(drawCode?: string): Promise<void> {
    await this.http.request(`/api/admin/draws/${encodeURIComponent(this.code(drawCode))}/complete`,
      { method: 'POST', admin: true });
    this.notify();
  }

  async cancelDraw(drawCode: string, reason: string): Promise<void> {
    await this.http.request(
      `/api/admin/draws/${encodeURIComponent(drawCode)}/cancel`,
      { method: 'POST', admin: true, body: { reason } },
    );
    this.notify();
  }

  // --- team ---

  async getTeamState(token: string): Promise<TeamState> {
    const state = await this.http.request<TeamStateResponse>(
      `/api/team/${encodeURIComponent(token)}/state`);
    return {
      batch: state.batch,
      publicDrawId: state.drawCode,
      category: state.category ?? null,
      drawStatus: state.drawStatus,
      attendanceStatus: state.attendanceStatus,
      participationStatus: state.participationStatus,
      canReveal: state.canReveal,
      revealState: state.revealState,
      colour: state.colour,
      revealedAt: state.revealedAt,
      method: state.method,
      wheelColours: state.wheelColours,
      waitingForCategory: state.waitingForCategory ?? null,
      waitingForRevealed: state.waitingForRevealed ?? 0,
      waitingForAllocated: state.waitingForAllocated ?? 0,
    };
  }

  async markReady(token: string): Promise<void> {
    await this.http.request(`/api/team/${encodeURIComponent(token)}/ready`, { method: 'POST' });
    this.notify();
  }

  /**
   * Releases this team's allocation.
   *
   * Nothing about which colour is returned is decided here. The response carries a colour the server fixed
   * inside the lock transaction; this method's only job is to hand it to the caller so the wheel can be
   * told where to stop.
   */
  async revealForToken(token: string): Promise<RevealResult> {
    const result = await this.http.request<RevealResponse>(
      `/api/team/${encodeURIComponent(token)}/reveal`, { method: 'POST' });
    this.notify();
    return {
      batchId: result.batchId,
      displayName: result.displayName,
      colour: result.colour,
      firstReveal: result.firstReveal,
      revealedAt: result.revealedAt,
      method: result.method,
    };
  }

  async completeRevealForToken(token: string): Promise<void> {
    await this.http.request(`/api/team/${encodeURIComponent(token)}/reveal/complete`,
      { method: 'POST' });
    this.notify();
  }

  /**
   * The admin fallback for a failed phone or network. Releases the existing allocation and publishes it;
   * the server chooses `ADMIN_ON_BEHALF` or `AUTO_REVEAL` from the team's attendance rather than trusting
   * the caller.
   */
  async revealOnBehalf(batchId: number, drawCode?: string): Promise<RevealResult> {
    const result = await this.http.request<RevealResponse>(
      `/api/admin/draws/${encodeURIComponent(this.code(drawCode))}/participants/${batchId}/reveal`,
      { method: 'POST', admin: true });
    this.notify();
    return {
      batchId: result.batchId,
      displayName: result.displayName,
      colour: result.colour,
      firstReveal: result.firstReveal,
      revealedAt: result.revealedAt,
      method: result.method,
    };
  }

  async completeRevealOnBehalf(batchId: number, drawCode?: string): Promise<void> {
    await this.http.request(
      `/api/admin/draws/${encodeURIComponent(this.code(drawCode))}/participants/${batchId}/reveal/complete`,
      { method: 'POST', admin: true });
    this.notify();
  }

  // --- public ---

  async getPublicLive(): Promise<PublicLiveState> {
    const live = await this.http.request<PublicLiveResponse>(
      `/api/public/draws/${encodeURIComponent(this.drawCode)}/live`);
    return toPublicLiveState(live);
  }

  async getPublicCeremony(): Promise<PublicCeremonyLive> {
    const ceremony = await this.http.request<PublicCeremonyResponse>(
      `/api/public/events/${encodeURIComponent(this.eventCode)}/live`);
    return {
      eventCode: ceremony.eventCode,
      eventName: ceremony.eventName,
      eventStatus: ceremony.eventStatus,
      activeCategory: ceremony.activeCategory ?? null,
      totalRevealed: ceremony.totalRevealed ?? 0,
      totalAllocated: ceremony.totalAllocated ?? 0,
      serverTime: ceremony.serverTime,
      rounds: (ceremony.rounds ?? []).map((round): PublicRoundLive => ({
        category: round.category,
        drawCode: round.drawCode,
        roundOrder: round.roundOrder,
        label: round.label,
        status: round.status,
        live: toPublicLiveState(round.live),
        waitingFor: round.waitingFor ?? null,
      })),
    };
  }

  /**
   * The verification package, or null while the draw is still running.
   *
   * A 409 here is the expected answer before completion, not a failure â€” the server withholds the package
   * because it contains the nonce, and releasing that early would let anyone brute-force the unrevealed
   * allocations out of the hash that has been on the projector since the lock.
   */
  async getVerificationPackage(): Promise<VerificationPackage | null> {
    try {
      return await this.http.request<VerificationPackage>(
        `/api/public/draws/${encodeURIComponent(this.drawCode)}/verification`);
    } catch (cause) {
      if (cause instanceof DrawApiError && cause.status === 409) {
        return null;
      }
      throw cause;
    }
  }

  // --- team access ---

  async issueTeamAccess(batchId: number, drawCode?: string): Promise<TeamAccessLink> {
    const issued = await this.http.request<IssuedTokenResponse>(
      `/api/admin/draws/${encodeURIComponent(this.code(drawCode))}/participants/${batchId}/issue-token`,
      { method: 'POST', admin: true });
    return { batchId: issued.batchId, token: issued.token, drawPath: issued.drawPath };
  }

  async resetToSeed(): Promise<void> {
    throw new DrawApiError('CONFLICT', 'NOT_SUPPORTED',
      'The rehearsal reset only exists in mock mode. A real draw is never reset â€” it is cancelled and '
      + 'replaced by a new one.', null, false);
  }

  /**
   * COMMITTEE_TEST_ONLY. Remove with the rest of the fairness test; see
   * backend/draw-app/src/main/java/com/rcc/jerseydraw/committeetest/README.md.
   *
   * Deliberately does not call `notify()`. Nothing about the draw changed, so waking every mounted view
   * would be a lie about a page that wrote nothing.
   */
  async runFairnessTest(drawCode?: string): Promise<FairnessTestResult> {
    return this.http.request<FairnessTestResult>(
      `/api/admin/fairness-test/draws/${encodeURIComponent(this.code(drawCode))}`,
      { method: 'POST', admin: true });
  }

  // --- live updates ---

  /**
   * Notification subscription: fires whenever draw state may have changed, so views re-read from REST.
   *
   * Backed by the WebSocket. A slow poll remains as a safety net at a fraction of the old rate — if the
   * socket dies in a way that neither `onclose` nor a failed ping catches (a silently black-holed
   * connection is the classic case), the ceremony still catches up within a few seconds rather than
   * appearing frozen.
   */
  subscribe(listener: () => void): () => void {
    this.listeners.add(listener);
    this.ensureLive();
    return () => {
      this.listeners.delete(listener);
      this.stopIfIdle();
    };
  }

  subscribeToEvents(listener: (event: DrawLiveEvent) => void): () => void {
    this.eventListeners.add(listener);
    this.ensureLive();
    return () => {
      this.eventListeners.delete(listener);
      this.stopIfIdle();
    };
  }

  subscribeToConnection(listener: (state: LiveConnectionState) => void): () => void {
    this.connectionListeners.add(listener);
    // Report the current state immediately so a mounting view does not start out blank.
    listener(this.stream?.state ?? 'OFFLINE');
    this.ensureLive();
    return () => {
      this.connectionListeners.delete(listener);
      this.stopIfIdle();
    };
  }

  identifyTeam(token: string): void {
    this.teamToken = token;
    this.stream?.identifyAs(token);
  }

  private ensureLive(): void {
    if (!this.stream) {
      this.stream = new DrawEventStream({
        apiBaseUrl: this.apiBaseUrl,
        drawCode: this.eventCode,
        scope: 'event',
        onEvent: (event) => {
          // Fan the event out to consumers that want detail, then tell everyone to re-read. The event is
          // the trigger; REST is still what the screen is drawn from.
          for (const listener of [...this.eventListeners]) listener(event);
          this.notify();
        },
        onResyncRequired: () => this.notify(),
        onConnectionChange: (state) => {
          for (const listener of [...this.connectionListeners]) listener(state);
        },
      });
      if (this.teamToken) {
        this.stream.identifyAs(this.teamToken);
      }
      this.stream.start();
    }
    if (this.safetyNetTimer === null) {
      this.safetyNetTimer = setInterval(() => this.notify(), this.safetyNetIntervalMs);
    }
  }

  private stopIfIdle(): void {
    if (this.listeners.size > 0 || this.eventListeners.size > 0 || this.connectionListeners.size > 0) {
      return;
    }
    this.stream?.stop();
    this.stream = null;
    if (this.safetyNetTimer !== null) {
      clearInterval(this.safetyNetTimer);
      this.safetyNetTimer = null;
    }
  }

  private notify(): void {
    for (const listener of [...this.listeners]) {
      listener();
    }
  }
}

// --- transport shapes -------------------------------------------------------------------------
// Mirrors of the Phase 3 responses. Kept here rather than shared with the domain types so a backend
// rename shows up as a compile error in exactly one file.

interface AdminParticipantResponse {
  batchId: number;
  batchYear: number;
  displayName: string;
  badgeInitials: string;
  participationStatus: ParticipationStatus;
  attendanceStatus: AttendanceStatus;
  revealState: RevealState;
  revealMethod: RevealMethod | null;
  revealedAt: string | null;
  includedInAllocation: boolean;
  linkIssued?: boolean;
  connected?: boolean;
  livePhase?: PublicLivePhase | null;
  category?: DrawCategory | null;
}

interface AdminOverviewResponse {
  eventName: string;
  drawCode: string;
  status: DrawStatus;
  counts: DrawCounts;
  commitmentHash: string | null;
  commitmentDisplay: string | null;
  algorithmVersion: string | null;
  lockedAt: string | null;
  startedAt: string | null;
  completedAt: string | null;
  cancelledAt: string | null;
  cancellationReason: string | null;
  participants: AdminParticipantResponse[];
}

interface BatchResponse {
  id: number;
  batchYear: number;
  displayName: string;
  badgeInitials: string;
  badgeUrl: string | null;
  teamLeaderName: string | null;
  eligibilityStatus: ParticipationStatus;
  drawCategory: DrawCategory | null;
  active: boolean;
}

interface EventOverviewResponse {
  eventCode: string;
  eventName: string;
  eventStatus: EventOverview['eventStatus'];
  activeColours: number;
  uncategorisedEligibleBatches: number;
  rounds: CeremonyRoundResponse[];
  canLockSenior: boolean;
  canOpenSenior: boolean;
  canLockJunior: boolean;
  canOpenJunior: boolean;
  canStartNew?: boolean;
}

interface CeremonyRoundResponse {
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
  waitingFor: DrawCategory | null;
}

function toRoundView(round: CeremonyRoundResponse): CeremonyRoundView {
  return {
    category: round.category,
    drawCode: round.drawCode,
    roundOrder: round.roundOrder,
    status: round.status,
    counts: round.counts,
    activeColours: round.activeColours,
    commitmentHash: round.commitmentHash,
    commitmentDisplay: round.commitmentDisplay,
    algorithmVersion: round.algorithmVersion,
    lockedAt: round.lockedAt,
    startedAt: round.startedAt,
    completedAt: round.completedAt,
    canLock: round.canLock,
    canOpen: round.canOpen,
    canComplete: round.canComplete,
    membershipFrozen: round.membershipFrozen,
    waitingFor: round.waitingFor,
  };
}

interface ColourResponse {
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

interface ValidationResponse {
  rules: Array<{ id: string; label: string; passed: boolean; detail: string | null }>;
  eligibleBatchCount: number;
  activeColourCount: number;
  allocatableCount: number;
  unusedColourCount: number;
  canLock: boolean;
}

interface LockResponse {
  drawCode: string;
  status: DrawStatus;
  lockedAt: string;
  algorithmVersion: string;
  allocatedCount: number;
  unusedColourCount: number;
  commitmentHash: string;
  commitmentDisplay: string;
  alreadyLocked: boolean;
}

interface TeamStateResponse {
  batch: { id: number; displayName: string; badgeInitials: string };
  drawCode: string;
  category?: DrawCategory | null;
  roundOrder?: number | null;
  drawStatus: DrawStatus;
  attendanceStatus: AttendanceStatus;
  participationStatus: ParticipationStatus;
  canReveal: boolean;
  revealState: RevealState;
  colour: JerseyColour | null;
  revealedAt: string | null;
  method: RevealMethod | null;
  wheelColours: JerseyColour[];
  waitingForCategory?: DrawCategory | null;
  waitingForRevealed?: number;
  waitingForAllocated?: number;
}

interface RevealResponse {
  batchId: number;
  displayName: string;
  badgeInitials: string;
  colour: JerseyColour;
  firstReveal: boolean;
  revealedAt: string;
  method: RevealMethod;
}

interface PublicBatchCardResponse {
  batchId: number;
  displayName: string;
  badgeInitials?: string;
  livePhase?: PublicLivePhase;
  attendanceStatus?: AttendanceStatus;
  linkIssued?: boolean;
  connected?: boolean;
  colour?: JerseyColour | null;
  revealedAt?: string | null;
  method?: RevealMethod | null;
}

interface PublicLiveResponse {
  eventName: string;
  drawCode: string;
  status: DrawStatus;
  counts: DrawCounts;
  commitmentDisplay: string | null;
  lockedAt: string | null;
  revealed: Array<{
    batchId: number;
    displayName: string;
    badgeInitials: string;
    colour: JerseyColour;
    revealedAt: string;
    method: RevealMethod;
  }>;
  nowDrawing: Array<{ batchId: number; displayName: string; badgeInitials?: string }>;
  pending: Array<{ batchId: number; displayName: string; badgeInitials?: string }>;
  batches?: PublicBatchCardResponse[];
}

interface PublicCeremonyResponse {
  eventCode: string;
  eventName: string;
  eventStatus: PublicCeremonyLive['eventStatus'];
  activeCategory: DrawCategory | null;
  totalRevealed: number;
  totalAllocated: number;
  serverTime: string;
  rounds: Array<{
    category: DrawCategory;
    drawCode: string;
    roundOrder: number;
    label: string;
    status: DrawStatus;
    live: PublicLiveResponse;
    waitingFor: DrawCategory | null;
  }>;
}

interface IssuedTokenResponse {
  batchId: number;
  token: string;
  drawPath: string;
}

function toAdminOverview(response: AdminOverviewResponse): AdminOverview {
  return {
    eventName: response.eventName,
    publicDrawId: response.drawCode,
    status: response.status,
    counts: toCounts(response.counts),
    commitmentHash: response.commitmentHash,
    commitmentDisplay: response.commitmentDisplay,
    lockedAt: response.lockedAt,
    ceremonyOpenedAt: response.startedAt,
    completedAt: response.completedAt,
    cancelledAt: response.cancelledAt ?? null,
    cancellationReason: response.cancellationReason ?? null,
    algorithm: response.algorithmVersion,
  };
}

function toCounts(counts: DrawCounts): DrawCounts {
  return {
    eligibleBatches: counts.eligibleBatches,
    activeColours: counts.activeColours,
    ready: counts.ready,
    notReady: counts.notReady,
    absent: counts.absent,
    allocated: counts.allocated,
    revealed: counts.revealed,
    pending: counts.pending,
    linkIssued: counts.linkIssued ?? 0,
    connected: counts.connected ?? 0,
    waiting: counts.waiting ?? 0,
    spinning: counts.spinning ?? 0,
    offline: counts.offline ?? 0,
  };
}

function toPublicBatchCard(card: PublicBatchCardResponse): PublicBatchCard {
  const phase = card.livePhase ?? 'AWAITING_LINK';
  const revealed = phase === 'REVEALED' && card.colour != null;
  return {
    batchId: card.batchId,
    displayName: card.displayName,
    badgeInitials: card.badgeInitials ?? initialsFor(card.displayName),
    livePhase: phase,
    attendanceStatus: card.attendanceStatus ?? 'NOT_READY',
    linkIssued: card.linkIssued ?? false,
    connected: card.connected ?? false,
    // Never surface a colour unless the phase is REVEALED — defensive against a leaky payload.
    colour: revealed ? card.colour! : null,
    revealedAt: revealed ? (card.revealedAt ?? null) : null,
    method: revealed ? (card.method ?? null) : null,
  };
}

function toPublicLiveState(live: PublicLiveResponse): PublicLiveState {
  return {
    eventName: live.eventName,
    publicDrawId: live.drawCode,
    status: live.status,
    counts: toCounts(live.counts),
    commitmentDisplay: live.commitmentDisplay,
    lockedAt: live.lockedAt,
    revealed: (live.revealed ?? []).map((entry) => ({
      batchId: entry.batchId,
      displayName: entry.displayName,
      badgeInitials: entry.badgeInitials,
      colour: entry.colour,
      revealedAt: entry.revealedAt,
      method: entry.method,
    })),
    nowDrawing: (live.nowDrawing ?? []).map((entry) => ({
      batchId: entry.batchId,
      displayName: entry.displayName,
      badgeInitials: entry.badgeInitials ?? initialsFor(entry.displayName),
    })),
    pending: (live.pending ?? []).map((entry) => ({
      batchId: entry.batchId,
      displayName: entry.displayName,
      ...(entry.badgeInitials ? { badgeInitials: entry.badgeInitials } : {}),
    })),
    batches: (live.batches ?? []).map(toPublicBatchCard),
  };
}

/** "2016 A/L" → "16". The public feed may send only a display name for mid-spin entries. */
function initialsFor(displayName: string): string {
  const year = displayName.match(/\d{4}/)?.[0];
  return year ? year.slice(-2) : displayName.slice(0, 2);
}
