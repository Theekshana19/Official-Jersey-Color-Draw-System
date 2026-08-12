import type { JerseyColour } from '@/domain/jerseyColour';
import type {
  AttendanceStatus,
  DrawCategory,
  ParticipationStatus,
  RevealMethod,
  RevealState,
} from '@/domain/draw';
import type {
  AdminOverview,
  BatchInput,
  BatchSummary,
  ColourAdminView,
  ColourInput,
  DrawCounts,
  DrawService,
  EventOverview,
  LockResult,
  PublicCeremonyLive,
  PublicLiveState,
  RevealResult,
  TeamAccessLink,
  TeamState,
  ValidationReport,
  VerificationPackage,
  DrawLiveEvent,
  LiveConnectionState,
  NewCeremonyResult,
  // COMMITTEE_TEST_ONLY
  FairnessTestResult,
} from '../contracts/DrawService';
import * as server from './server/mockServer';
import {
  canonicalForm,
  commit,
  commitmentDisplay,
  COMMITMENT_FORMAT_VERSION,
} from './server/canonicalCommitment';

/**
 * Implements `DrawService` over the in-browser mock server.
 *
 * This class is the redaction boundary. Rows come in from `server` with allocations attached;
 * nothing leaves with an unrevealed colour on it. Everything above this file — hooks, pages,
 * components — is therefore incapable of accidentally rendering a hidden result, which is the
 * property that has to survive into Phase 3 when `ApiDrawService` takes over.
 */
export class MockDrawService implements DrawService {
  readonly mode = 'mock' as const;

  // --- admin ---

  async getAdminOverview(_drawCode?: string): Promise<AdminOverview> {
    const database = server.read();
    const { draw, event } = database;
    return {
      eventName: event.name,
      publicDrawId: draw.publicDrawId,
      status: draw.status,
      counts: countsOf(database),
      commitmentHash: draw.commitmentHash,
      commitmentDisplay: draw.commitmentHash ? commitmentDisplay(draw.commitmentHash) : null,
      lockedAt: draw.lockedAt,
      ceremonyOpenedAt: draw.ceremonyOpenedAt,
      completedAt: draw.completedAt,
      cancelledAt: draw.cancelledAt,
      cancellationReason: draw.cancellationReason,
      algorithm: draw.algorithm,
    };
  }

  async getEventOverview(): Promise<EventOverview> {
    const overview = await this.getAdminOverview();
    const batches = await this.listBatches();
    const senior = batches.filter((batch) => batch.drawCategory === 'SENIOR');
    const junior = batches.filter((batch) => batch.drawCategory === 'JUNIOR');
    const counts = (rows: BatchSummary[]) => ({
      eligible: rows.filter((batch) => batch.participationStatus === 'ELIGIBLE').length,
      ready: rows.filter((batch) => batch.attendanceStatus === 'READY').length,
      notReady: rows.filter((batch) => batch.attendanceStatus === 'NOT_READY').length,
      absent: rows.filter((batch) => batch.attendanceStatus === 'ABSENT').length,
      allocated: overview.counts.allocated,
      revealed: overview.counts.revealed,
      pending: overview.counts.pending,
    });
    return {
      eventCode: 'RCC-LEGENDS-2026',
      eventName: overview.eventName,
      eventStatus: 'SETUP',
      activeColours: overview.counts.activeColours,
      uncategorisedEligibleBatches: batches.filter(
        (batch) => batch.participationStatus === 'ELIGIBLE' && batch.drawCategory == null,
      ).length,
      rounds: [
        {
          category: 'SENIOR',
          drawCode: `${overview.publicDrawId}-S`,
          roundOrder: 1,
          status: overview.status,
          counts: counts(senior),
          activeColours: overview.counts.activeColours,
          commitmentHash: overview.commitmentHash,
          commitmentDisplay: overview.commitmentDisplay,
          algorithmVersion: overview.algorithm,
          lockedAt: overview.lockedAt,
          startedAt: overview.ceremonyOpenedAt,
          completedAt: overview.completedAt,
          canLock: overview.status === 'DRAFT' || overview.status === 'READY_FOR_DRAW',
          canOpen: overview.status === 'LOCKED',
          canComplete: overview.status === 'LIVE',
          membershipFrozen: false,
          waitingFor: null,
        },
        {
          category: 'JUNIOR',
          drawCode: `${overview.publicDrawId}-J`,
          roundOrder: 2,
          status: 'DRAFT',
          counts: counts(junior),
          activeColours: overview.counts.activeColours,
          commitmentHash: null,
          commitmentDisplay: null,
          algorithmVersion: null,
          lockedAt: null,
          startedAt: null,
          completedAt: null,
          canLock: false,
          canOpen: false,
          canComplete: false,
          membershipFrozen: false,
          waitingFor: 'SENIOR',
        },
      ],
      canLockSenior: true,
      canOpenSenior: false,
      canLockJunior: false,
      canOpenJunior: false,
      canStartNew: false,
    };
  }

  async listBatches(): Promise<BatchSummary[]> {
    const database = server.read();
    return database.batches
      .slice()
      .sort((a, b) => a.batchYear - b.batchYear)
      .map((batch) => ({
        id: batch.id,
        batchYear: batch.batchYear,
        displayName: batch.displayName,
        badgeInitials: badgeInitials(batch.batchYear),
        participationStatus: batch.participationStatus,
        attendanceStatus: batch.attendanceStatus,
        teamLeaderName: batch.teamLeaderName,
        badgeUrl: null,
        active: batch.active ?? true,
        revealState: server.revealStateFor(database, batch.id),
        drawCategory: (batch.batchYear <= 2008 ? 'SENIOR' : 'JUNIOR') as DrawCategory,
      }));
  }

  async saveBatch(input: BatchInput): Promise<void> {
    server.transact((db) => {
      server.assertSetupEditable(db);
      if (input.id != null) {
        const batch = server.batchById(db, input.id);
        batch.batchYear = input.batchYear;
        batch.displayName = input.displayName;
        batch.teamLeaderName = input.teamLeaderName;
        batch.participationStatus = input.participationStatus;
        return;
      }
      const nextId = Math.max(0, ...db.batches.map((batch) => batch.id)) + 1;
      db.batches.push({
        id: nextId,
        batchYear: input.batchYear,
        displayName: input.displayName,
        teamLeaderName: input.teamLeaderName,
        participationStatus: input.participationStatus,
        attendanceStatus: 'NOT_READY',
        accessToken: crypto.randomUUID().replace(/-/g, ''),
        active: true,
      });
      if (db.draw.status === 'READY_FOR_DRAW') db.draw.status = 'DRAFT';
    });
  }

  async deactivateBatch(batchId: number): Promise<void> {
    server.transact((db) => {
      server.batchById(db, batchId).active = false;
    });
  }

  async reactivateBatch(batchId: number): Promise<void> {
    server.transact((db) => {
      server.batchById(db, batchId).active = true;
    });
  }

  async ensureBatchYears(
    fromYear: number,
    toYear: number,
    _seniorThroughYear?: number,
  ): Promise<number> {
    let created = 0;
    server.transact((db) => {
      const existing = new Set(db.batches.map((batch) => batch.batchYear));
      let nextId = Math.max(0, ...db.batches.map((batch) => batch.id)) + 1;
      for (let year = fromYear; year <= toYear; year += 1) {
        if (existing.has(year)) {
          const batch = db.batches.find((row) => row.batchYear === year);
          if (batch && !batch.active) batch.active = true;
          continue;
        }
        db.batches.push({
          id: nextId,
          batchYear: year,
          displayName: `${year} A/L`,
          teamLeaderName: null,
          participationStatus: 'ELIGIBLE',
          attendanceStatus: 'NOT_READY',
          accessToken: crypto.randomUUID().replace(/-/g, ''),
          active: true,
        });
        nextId += 1;
        created += 1;
      }
    });
    return created;
  }

  async setParticipation(
    batchId: number,
    status: ParticipationStatus,
    _drawCode?: string,
  ): Promise<void> {
    server.setParticipation(batchId, status);
  }

  async setAttendance(
    batchId: number,
    status: AttendanceStatus,
    _drawCode?: string,
  ): Promise<void> {
    server.setAttendance(batchId, status);
  }

  async setBatchCategory(_batchId: number, _category: DrawCategory): Promise<void> {
    // Mock keeps year-derived categories; real API is the authority for edits.
  }

  async setBatchCategoryRange(
    _fromYear: number,
    _toYear: number,
    _category: DrawCategory,
  ): Promise<number> {
    return 0;
  }

  async listColours(): Promise<ColourAdminView[]> {
    return server
      .read()
      .colours.slice()
      .sort((a, b) => a.displayOrder - b.displayOrder || a.colourNumber - b.colourNumber)
      .map((colour) => ({ ...colour }));
  }

  async saveColour(input: ColourInput): Promise<void> {
    server.transact((db) => {
      server.assertSetupEditable(db);
      if (input.id != null) {
        const existing = db.colours.find((colour) => colour.id === input.id);
        if (!existing) throw new server.MockApiError('COLOUR_MISSING', 'No such colour.');
        Object.assign(existing, input, { id: existing.id });
      } else {
        const nextId = Math.max(0, ...db.colours.map((colour) => colour.id)) + 1;
        db.colours.push({ ...input, id: nextId });
      }
      if (db.draw.status === 'READY_FOR_DRAW') db.draw.status = 'DRAFT';
    });
  }

  async getValidation(_drawCode?: string): Promise<ValidationReport> {
    const database = server.read();
    const rules = server.validate(database);
    const eligible = server.eligibleBatches(database).length;
    const colours = server.activeColours(database).length;
    return {
      rules,
      eligibleBatchCount: eligible,
      activeColourCount: colours,
      allocatableCount: Math.min(eligible, colours),
      unusedColourCount: Math.max(0, colours - eligible),
      canLock: rules.every((rule) => rule.passed),
    };
  }

  // --- lifecycle ---

  async markReadyForDraw(_drawCode?: string): Promise<void> {
    server.markReadyForDraw();
  }

  async returnToDraft(_drawCode?: string): Promise<void> {
    server.returnToDraft();
  }

  async lockDraw(_idempotencyKey: string, _drawCode?: string): Promise<LockResult> {
    const database = server.read();
    // A retried lock returns the original result rather than allocating a second time.
    if (database.draw.status === 'LOCKED' || database.draw.status === 'LIVE') {
      const hash = database.draw.commitmentHash!;
      return {
        publicDrawId: database.draw.publicDrawId,
        status: database.draw.status,
        lockedAt: database.draw.lockedAt!,
        algorithm: database.draw.algorithm!,
        allocatedCount: database.allocations.length,
        unusedColourCount: Math.max(
          0,
          server.activeColours(database).length - database.allocations.length,
        ),
        commitmentHash: hash,
        commitmentDisplay: commitmentDisplay(hash),
      };
    }

    const outcome = await server.lockDraw();
    return {
      publicDrawId: database.draw.publicDrawId,
      status: 'LOCKED',
      lockedAt: outcome.lockedAt,
      algorithm: outcome.algorithm,
      allocatedCount: outcome.allocatedCount,
      unusedColourCount: outcome.unusedColourCount,
      commitmentHash: outcome.commitmentHash,
      commitmentDisplay: outcome.commitmentDisplay,
    };
  }

  async openCeremony(_drawCode?: string): Promise<void> {
    server.openCeremony();
  }

  async completeDraw(_drawCode?: string): Promise<void> {
    server.completeDraw();
  }

  async cancelDraw(_drawCode: string, reason: string): Promise<void> {
    if (!reason.trim()) {
      throw new server.MockApiError('VALIDATION', 'A cancellation reason is required.');
    }
    server.cancelDraw(reason.trim());
  }

  async startNewCeremony(): Promise<NewCeremonyResult> {
    const overview = await this.getAdminOverview();
    return {
      series: 2,
      seniorDrawCode: `${overview.publicDrawId}-S2`,
      juniorDrawCode: `${overview.publicDrawId}-J2`,
    };
  }

  // --- team ---

  async getTeamState(token: string): Promise<TeamState> {
    const database = server.read();
    const batch = database.batches.find((candidate) => candidate.accessToken === token);
    if (!batch) {
      throw new server.MockApiError('INVALID_TOKEN', 'This draw link is not recognised.');
    }

    const revealState = server.revealStateFor(database, batch.id);
    const allocation = server.allocationFor(database, batch.id);

    // The colour is attached only once this batch has begun revealing. Before that it is absent
    // from the payload entirely — not hidden by a flag the UI has to remember to respect.
    const colour: JerseyColour | null =
      revealState === 'UNREVEALED' || !allocation
        ? null
        : toJerseyColour(server.colourById(database, allocation.colourId));

    return {
      batch: {
        id: batch.id,
        displayName: batch.displayName,
        badgeInitials: badgeInitials(batch.batchYear),
      },
      publicDrawId: database.draw.publicDrawId,
      category: (batch.batchYear <= 2008 ? 'SENIOR' : 'JUNIOR') as DrawCategory,
      drawStatus: database.draw.status,
      attendanceStatus: batch.attendanceStatus,
      participationStatus: batch.participationStatus,
      canReveal:
        database.draw.status === 'LIVE' &&
        batch.attendanceStatus === 'READY' &&
        revealState === 'UNREVEALED',
      revealState,
      colour,
      revealedAt: allocation?.revealedAt ?? null,
      method: allocation?.method ?? null,
      wheelColours: server.activeColours(database).map(toJerseyColour),
      waitingForCategory: null,
      waitingForRevealed: 0,
      waitingForAllocated: 0,
    };
  }

  async markReady(token: string): Promise<void> {
    server.transact((db) => {
      const batch = db.batches.find((candidate) => candidate.accessToken === token);
      if (!batch) throw new server.MockApiError('INVALID_TOKEN', 'Unrecognised draw link.');
      batch.attendanceStatus = 'READY';
    });
  }

  async revealForToken(token: string): Promise<RevealResult> {
    return this.releaseFor(this.batchForToken(token), 'LIVE_SPIN');
  }

  async completeRevealForToken(token: string): Promise<void> {
    server.completeReveal(this.batchForToken(token));
  }

  /**
   * Mirrors the backend ceremony path: release only. Publish with {@link completeRevealOnBehalf}.
   */
  async revealOnBehalf(batchId: number, _drawCode?: string): Promise<RevealResult> {
    const database = server.read();
    const attendance = server.batchById(database, batchId).attendanceStatus;
    const method: RevealMethod = attendance === 'READY' ? 'ADMIN_ON_BEHALF' : 'AUTO_REVEAL';
    return this.releaseFor(batchId, method);
  }

  async completeRevealOnBehalf(batchId: number, _drawCode?: string): Promise<void> {
    server.completeReveal(batchId);
  }

  private async releaseFor(batchId: number, method: RevealMethod): Promise<RevealResult> {
    const outcome = server.reveal(batchId, method);
    const database = server.read();
    return {
      batchId,
      displayName: server.batchById(database, batchId).displayName,
      colour: toJerseyColour(server.colourById(database, outcome.colourId)),
      firstReveal: outcome.firstReveal,
      revealedAt: outcome.revealedAt,
      method: outcome.method,
    };
  }

  private batchForToken(token: string): number {
    const batch = server.read().batches.find((candidate) => candidate.accessToken === token);
    if (!batch) {
      throw new server.MockApiError('INVALID_TOKEN', 'This draw link is not recognised.');
    }
    return batch.id;
  }

  // --- public ---

  async getPublicLive(): Promise<PublicLiveState> {
    const database = server.read();
    const byId = new Map(database.batches.map((batch) => [batch.id, batch]));

    const revealed = database.allocations
      .filter((allocation) => allocation.revealState === 'REVEALED')
      .sort((a, b) => (a.revealedAt ?? '').localeCompare(b.revealedAt ?? ''))
      .map((allocation) => {
        const batch = byId.get(allocation.batchId)!;
        return {
          batchId: allocation.batchId,
          displayName: batch.displayName,
          badgeInitials: badgeInitials(batch.batchYear),
          colour: toJerseyColour(server.colourById(database, allocation.colourId)),
          revealedAt: allocation.revealedAt!,
          method: allocation.method!,
        };
      });

    const nowDrawing = database.allocations
      .filter((allocation) => allocation.revealState === 'REVEALING')
      .map((allocation) => {
        const batch = byId.get(allocation.batchId)!;
        return {
          batchId: allocation.batchId,
          displayName: batch.displayName,
          badgeInitials: badgeInitials(batch.batchYear),
        };
      });

    // Identity only. The results wall shows a locked placeholder for these.
    const pending = database.allocations
      .filter((allocation) => allocation.revealState === 'UNREVEALED')
      .map((allocation) => ({
        batchId: allocation.batchId,
        displayName: byId.get(allocation.batchId)!.displayName,
      }));

    return {
      eventName: database.event.name,
      publicDrawId: database.draw.publicDrawId,
      status: database.draw.status,
      counts: countsOf(database),
      commitmentDisplay: database.draw.commitmentHash
        ? commitmentDisplay(database.draw.commitmentHash)
        : null,
      lockedAt: database.draw.lockedAt,
      revealed,
      nowDrawing,
      pending,
      batches: [],
    };
  }

  async getPublicCeremony(): Promise<PublicCeremonyLive> {
    const live = await this.getPublicLive();
    const overview = await this.getEventOverview();
    const senior = overview.rounds.find((round) => round.category === 'SENIOR');
    const junior = overview.rounds.find((round) => round.category === 'JUNIOR');

    const asRound = (
      category: 'SENIOR' | 'JUNIOR',
      roundOrder: number,
      drawCode: string,
      status: PublicLiveState['status'],
    ) => ({
      category,
      drawCode,
      roundOrder,
      label: `ROUND ${String(roundOrder).padStart(2, '0')}`,
      status,
      live: {
        ...live,
        publicDrawId: drawCode,
        status,
      },
      waitingFor: category === 'JUNIOR' && live.status !== 'COMPLETED' ? ('SENIOR' as const) : null,
    });

    return {
      eventCode: overview.eventCode,
      eventName: live.eventName,
      eventStatus: overview.eventStatus,
      activeCategory: live.status === 'LIVE' || live.status === 'LOCKED' ? 'SENIOR' : null,
      totalRevealed: live.counts.revealed,
      totalAllocated: live.counts.allocated,
      serverTime: new Date().toISOString(),
      rounds: [
        asRound('SENIOR', 1, senior?.drawCode ?? `${live.publicDrawId}-S`, live.status),
        asRound('JUNIOR', 2, junior?.drawCode ?? `${live.publicDrawId}-J`, 'DRAFT'),
      ],
    };
  }

  /**
   * The verification package, once the draw is complete.
   *
   * Rebuilt from the stored facts with the same `RCC-COMMITMENT-V1` implementation the mock lock used, so
   * the mock exercises the real verification path rather than asserting success.
   */
  async getVerificationPackage(): Promise<VerificationPackage | null> {
    const database = server.read();
    if (database.draw.status !== 'COMPLETED' || !database.draw.nonce) {
      return null;
    }

    const batchIds = database.allocations.map((allocation) => allocation.batchId).sort((a, b) => a - b);
    const colourIds = server.activeColours(database).map((colour) => colour.id).sort((a, b) => a - b);
    const allocations = database.allocations
      .map(({ batchId, colourId }) => ({ batchId, colourId }))
      .sort((a, b) => a.batchId - b.batchId);

    const facts = {
      drawId: database.draw.publicDrawId,
      eventId: database.event.id,
      lockedAt: new Date(database.draw.lockedAt!),
      algorithm: database.draw.algorithm!,
      batchIds,
      colourIds,
      allocations,
      nonce: database.draw.nonce,
    };

    const recomputed = await commit(facts);
    const verified = recomputed === database.draw.commitmentHash;

    return {
      canonicalFormVersion: COMMITMENT_FORMAT_VERSION,
      drawCode: database.draw.publicDrawId,
      lockedAt: database.draw.lockedAt!,
      algorithm: database.draw.algorithm!,
      allocations,
      nonce: database.draw.nonce,
      commitmentHash: database.draw.commitmentHash!,
      canonicalForm: canonicalForm(facts),
      verified,
      summary: verified
        ? 'VERIFIED — allocations are unchanged since the draw was locked.'
        : 'FAILED — the published allocations do not match the committed hash.',
    };
  }

  subscribe(listener: () => void): () => void {
    return server.subscribe(listener);
  }

  /**
   * The mock has no server to push events, so it synthesises the two the projector's queue needs by watching
   * its own store for reveal-state transitions.
   *
   * Sequence numbers are local and monotonic. They exist so the projector code path is identical in both
   * modes — a rehearsal without a backend still exercises the queue rather than a different branch.
   */
  subscribeToEvents(listener: (event: DrawLiveEvent) => void): () => void {
    let previous = this.revealSnapshot();

    return server.subscribe(() => {
      const current = this.revealSnapshot();
      for (const [batchId, state] of current) {
        const before = previous.get(batchId);
        if (before === state) continue;

        if (state === 'REVEALING') {
          listener(this.synthesise('TEAM_REVEAL_STARTED', batchId));
        } else if (state === 'REVEALED') {
          listener(this.synthesise('TEAM_REVEALED', batchId));
        }
      }
      previous = current;
    });
  }

  /** Always connected: there is no socket to lose when the "server" is a function call away. */
  subscribeToConnection(listener: (state: LiveConnectionState) => void): () => void {
    listener('CONNECTED');
    return () => {
      // Nothing to unsubscribe from.
    };
  }

  identifyTeam(_token: string): void {
    // No presence tracking in mock mode.
  }

  private revealSnapshot(): Map<number, RevealState> {
    const database = server.read();
    return new Map(database.allocations.map((allocation) =>
      [allocation.batchId, allocation.revealState]));
  }

  private synthesise(
    eventType: 'TEAM_REVEAL_STARTED' | 'TEAM_REVEALED',
    batchId: number,
  ): DrawLiveEvent {
    const database = server.read();
    const batch = server.batchById(database, batchId);
    const allocation = server.allocationFor(database, batchId);

    const payload: Record<string, unknown> = {
      batchId,
      displayName: batch.displayName,
      badgeInitials: String(batch.batchYear % 100),
    };
    // Only the finished reveal carries a colour, exactly as the real events do.
    if (eventType === 'TEAM_REVEALED' && allocation) {
      payload.colour = toJerseyColour(server.colourById(database, allocation.colourId));
      payload.revealedAt = allocation.revealedAt;
      payload.method = allocation.method;
    }

    this.localSequence += 1;
    return {
      eventId: `mock-${this.localSequence}`,
      drawCode: database.draw.publicDrawId,
      eventType,
      sequenceNumber: this.localSequence,
      occurredAt: new Date().toISOString(),
      payload,
    };
  }

  private localSequence = 0;

  async resetToSeed(): Promise<void> {
    server.resetToSeed();
  }

  /**
   * COMMITTEE_TEST_ONLY. Refused on purpose, and this refusal is the interesting part.
   *
   * The fairness test exists to show the committee the engine that runs the real draw. Satisfying it here
   * would mean writing a second shuffle in the browser — which would demonstrate nothing about the
   * ceremony and would be the exact thing the feature was specified never to contain. Mock mode therefore
   * has no fairness test; run it against the backend.
   */
  async runFairnessTest(_drawCode?: string): Promise<FairnessTestResult> {
    throw new Error(
      'The fairness test runs the backend allocation engine, so it needs the real API. '
      + 'Start Spring Boot and open the control centre without VITE_DRAW_MODE=mock.',
    );
  }

  /**
   * Issues a fresh token, replacing any previous one for that batch — the same semantics as the backend,
   * so the admin UI behaves identically in both modes.
   */
  async issueTeamAccess(batchId: number, _drawCode?: string): Promise<TeamAccessLink> {
    const token = server.issueAccessToken(batchId);
    return { batchId, token, drawPath: `/draw/${token}` };
  }
}

// --- mapping helpers ---------------------------------------------------------------------------

function countsOf(database: server.MockDatabase): DrawCounts {
  const eligible = server.eligibleBatches(database);
  const attendance = (status: AttendanceStatus) =>
    eligible.filter((batch) => batch.attendanceStatus === status).length;
  const revealed = database.allocations.filter(
    (allocation) => allocation.revealState === 'REVEALED',
  ).length;

  return {
    eligibleBatches: eligible.length,
    activeColours: server.activeColours(database).length,
    ready: attendance('READY'),
    notReady: attendance('NOT_READY'),
    absent: attendance('ABSENT'),
    allocated: database.allocations.length,
    revealed,
    pending: database.allocations.length - revealed,
  };
}

/** Strips the admin-only fields so the public and team payloads carry no more than they need. */
function toJerseyColour(colour: server.ColourRow): JerseyColour {
  return {
    id: colour.id,
    colourNumber: colour.colourNumber,
    name: colour.name,
    primaryHex: colour.primaryHex,
    secondaryHex: colour.secondaryHex,
    accentHex: colour.accentHex,
    frontImageUrl: colour.frontImageUrl,
    backImageUrl: colour.backImageUrl,
  };
}

/** "2016 A/L" reads as "16" on a badge. */
function badgeInitials(batchYear: number): string {
  return String(batchYear).slice(-2);
}
