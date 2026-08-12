import { beforeEach, describe, expect, it } from 'vitest';
import { MockDrawService } from './MockDrawService';
import type { BatchSummary } from '../contracts/DrawService';

/**
 * Walks the ceremony end to end against the mock, plus the properties that must hold at every step.
 *
 * The mock is no longer the authority for a real ceremony — `ApiDrawService` is — but it remains the
 * fixture the frontend is tested against without a backend, so it has to keep behaving exactly like the
 * server. These tests are what stop the two drifting apart: every rule asserted here has a counterpart in
 * the backend's integration suite.
 */
describe('mock ceremony', () => {
  let service: MockDrawService;

  beforeEach(async () => {
    service = new MockDrawService();
    await service.resetToSeed();
  });

  const ready = async (): Promise<BatchSummary> => {
    const batches = await service.listBatches();
    const found = batches.find((batch) => batch.attendanceStatus === 'READY');
    if (!found) throw new Error('no ready batch in the seed');
    return found;
  };

  const tokenFor = async (batchId: number): Promise<string> =>
    (await service.issueTeamAccess(batchId)).token;

  it('reports itself as the mock, never the authority', () => {
    expect(service.mode).toBe('mock');
  });

  it('seeds 20 eligible batches, 20 colours, and mixed readiness', async () => {
    const overview = await service.getAdminOverview();

    expect(overview.status).toBe('DRAFT');
    expect(overview.counts.eligibleBatches).toBe(20);
    expect(overview.counts.activeColours).toBe(20);
    expect(overview.counts.ready).toBe(17);
    expect(overview.counts.notReady).toBe(2);
    expect(overview.counts.absent).toBe(1);
    expect(overview.commitmentHash).toBeNull();
  });

  it('validates before it will lock', async () => {
    const report = await service.getValidation();

    expect(report.canLock).toBe(true);
    expect(report.allocatableCount).toBe(20);
    expect(report.unusedColourCount).toBe(0);
  });

  it('allocates every eligible batch a unique colour and publishes a commitment', async () => {
    const result = await service.lockDraw('key-1');

    expect(result.status).toBe('LOCKED');
    expect(result.allocatedCount).toBe(20);
    expect(result.commitmentHash).toMatch(/^[0-9a-f]{64}$/);
    expect(result.algorithm).toBe('RCC_SECURE_SHUFFLE_V1');
  });

  it('allocates absent and not-ready batches exactly like ready ones', async () => {
    await service.lockDraw('key-1');
    await service.openCeremony();

    const batches = await service.listBatches();
    const stragglers = batches.filter((batch) => batch.attendanceStatus !== 'READY');
    expect(stragglers).toHaveLength(3);

    for (const batch of stragglers) {
      const revealed = await service.revealOnBehalf(batch.id);
      expect(revealed.colour).toBeTruthy();
    }
  });

  it('is a bijection across all 20 batches', async () => {
    await service.lockDraw('key-1');
    await service.openCeremony();

    const batches = await service.listBatches();
    const colourIds: number[] = [];
    for (const batch of batches) {
      colourIds.push((await service.revealOnBehalf(batch.id)).colour.id);
    }

    expect(colourIds).toHaveLength(20);
    expect(new Set(colourIds).size).toBe(20);
  });

  it('a retried lock returns the original allocation instead of drawing again', async () => {
    const first = await service.lockDraw('key-1');
    const retry = await service.lockDraw('key-1');

    expect(retry.commitmentHash).toBe(first.commitmentHash);
    expect(retry.lockedAt).toBe(first.lockedAt);
  });

  it('locks fine with a withdrawal, leaving one colour unused', async () => {
    const batches = await service.listBatches();
    await service.setParticipation(batches[0]!.id, 'WITHDRAWN');

    const report = await service.getValidation();
    expect(report.allocatableCount).toBe(19);
    expect(report.unusedColourCount).toBe(1);

    const result = await service.lockDraw('key-1');
    expect(result.allocatedCount).toBe(19);
    expect(result.unusedColourCount).toBe(1);
  });

  it('freezes participation once locked, but never readiness', async () => {
    const batches = await service.listBatches();
    await service.lockDraw('key-1');

    await expect(service.setParticipation(batches[0]!.id, 'WITHDRAWN')).rejects.toThrow(/locked/i);
    await expect(service.setAttendance(batches[0]!.id, 'NOT_READY')).resolves.toBeUndefined();
  });

  // --- secrecy ---

  it('never exposes an unrevealed colour to the admin', async () => {
    await service.lockDraw('key-1');

    const overview = await service.getAdminOverview();
    const batches = await service.listBatches();

    expect(JSON.stringify(overview)).not.toMatch(/colourId|primaryHex/);
    expect(JSON.stringify(batches)).not.toMatch(/colourId|primaryHex/);
    expect(overview.counts.allocated).toBe(20);
    expect(overview.counts.revealed).toBe(0);
  });

  it('never exposes an unrevealed colour to a team', async () => {
    await service.lockDraw('key-1');
    const batch = await ready();

    const state = await service.getTeamState(await tokenFor(batch.id));

    expect(state.drawStatus).toBe('LOCKED');
    expect(state.colour).toBeNull();
    expect(state.revealState).toBe('UNREVEALED');
    expect(state.canReveal).toBe(false);
    // The wheel face is public by design — all twenty colours are on it for everyone.
    expect(state.wheelColours).toHaveLength(20);
  });

  it('never exposes an unrevealed colour on the public feed', async () => {
    await service.lockDraw('key-1');
    await service.openCeremony();

    const live = await service.getPublicLive();

    expect(live.revealed).toHaveLength(0);
    expect(live.pending).toHaveLength(20);
    for (const entry of live.pending) {
      expect(Object.keys(entry).sort()).toEqual(['batchId', 'displayName']);
    }
    expect(JSON.stringify(live)).not.toMatch(/primaryHex/);
  });

  it('withholds the verification package until the draw completes', async () => {
    await service.lockDraw('key-1');
    await expect(service.getVerificationPackage()).resolves.toBeNull();

    await service.openCeremony();
    await expect(service.getVerificationPackage()).resolves.toBeNull();
  });

  // --- team access ---

  it('issues a fresh token each time and invalidates the previous one', async () => {
    await service.lockDraw('key-1');
    const batch = await ready();

    const first = await service.issueTeamAccess(batch.id);
    expect(first.drawPath).toBe(`/draw/${first.token}`);
    await expect(service.getTeamState(first.token)).resolves.toBeTruthy();

    const second = await service.issueTeamAccess(batch.id);
    expect(second.token).not.toBe(first.token);

    await expect(service.getTeamState(second.token)).resolves.toBeTruthy();
    await expect(service.getTeamState(first.token)).rejects.toThrow(/not recognised/i);
  });

  it('refuses an unknown token', async () => {
    await service.lockDraw('key-1');
    await expect(service.getTeamState('not-a-real-token')).rejects.toThrow(/not recognised/i);
    await expect(service.revealForToken('not-a-real-token')).rejects.toThrow(/not recognised/i);
  });

  // --- reveal ---

  it('will not reveal before the ceremony is open', async () => {
    await service.lockDraw('key-1');
    const batch = await ready();

    await expect(service.revealForToken(await tokenFor(batch.id))).rejects.toThrow(/not open/i);
  });

  it('will not let a not-ready team spin for itself, but the admin can release it', async () => {
    await service.lockDraw('key-1');
    await service.openCeremony();

    const batches = await service.listBatches();
    const absent = batches.find((batch) => batch.attendanceStatus === 'ABSENT')!;

    await expect(service.revealForToken(await tokenFor(absent.id)))
      .rejects.toThrow(/not marked ready/i);

    const released = await service.revealOnBehalf(absent.id);
    expect(released.method).toBe('AUTO_REVEAL');
    expect(released.firstReveal).toBe(true);
  });

  it('publishes to the projector only when the animation finishes', async () => {
    await service.lockDraw('key-1');
    await service.openCeremony();
    const batch = await ready();
    const token = await tokenFor(batch.id);

    await service.revealForToken(token);

    let live = await service.getPublicLive();
    expect(live.nowDrawing.map((entry) => entry.batchId)).toContain(batch.id);
    expect(live.revealed).toHaveLength(0);

    await service.completeRevealForToken(token);

    live = await service.getPublicLive();
    expect(live.nowDrawing).toHaveLength(0);
    expect(live.revealed).toHaveLength(1);
    expect(live.revealed[0]!.batchId).toBe(batch.id);
    expect(live.counts.revealed).toBe(1);
  });

  it('recovers the same result after a refresh, and never issues a new one', async () => {
    await service.lockDraw('key-1');
    await service.openCeremony();
    const batch = await ready();
    const token = await tokenFor(batch.id);

    const first = await service.revealForToken(token);
    expect(first.firstReveal).toBe(true);

    // The phone drops mid-spin and reloads.
    const recovered = await service.getTeamState(token);
    expect(recovered.colour?.id).toBe(first.colour.id);
    expect(recovered.revealedAt).toBe(first.revealedAt);
    expect(recovered.canReveal).toBe(false);

    // Calling reveal again is not an error and does not re-roll.
    const again = await service.revealForToken(token);
    expect(again.firstReveal).toBe(false);
    expect(again.colour.id).toBe(first.colour.id);
    expect(again.revealedAt).toBe(first.revealedAt);
    expect(again.method).toBe('LIVE_SPIN');

    // Even an admin releasing it afterwards cannot change the recorded method or colour.
    const viaAdmin = await service.revealOnBehalf(batch.id);
    expect(viaAdmin.method).toBe('LIVE_SPIN');
    expect(viaAdmin.colour.id).toBe(first.colour.id);
  });

  // --- completion ---

  it('will not complete until every allocation is revealed', async () => {
    await service.lockDraw('key-1');
    await service.openCeremony();
    const batch = await ready();
    const token = await tokenFor(batch.id);
    await service.revealForToken(token);
    await service.completeRevealForToken(token);

    await expect(service.completeDraw()).rejects.toThrow(/1 of 20/);
  });

  it('runs the full ceremony from draft to completed, and verifies', async () => {
    expect((await service.getAdminOverview()).status).toBe('DRAFT');
    const lock = await service.lockDraw('key-1');
    expect(lock.allocatedCount).toBe(20);
    await service.openCeremony();

    const batches = await service.listBatches();
    const readyBatches = batches.filter((batch) => batch.attendanceStatus === 'READY');
    const stragglers = batches.filter((batch) => batch.attendanceStatus !== 'READY');

    // Ready teams spin for themselves.
    for (const batch of readyBatches) {
      const token = await tokenFor(batch.id);
      const revealed = await service.revealForToken(token);
      expect(revealed.firstReveal).toBe(true);
      await service.completeRevealForToken(token);
    }

    // One straggler arrives late and is marked ready, then spins normally.
    const late = stragglers[0]!;
    await service.setAttendance(late.id, 'READY');
    const lateToken = await tokenFor(late.id);
    expect((await service.revealForToken(lateToken)).method).toBe('LIVE_SPIN');
    await service.completeRevealForToken(lateToken);

    // The rest are released by the admin at the end.
    for (const batch of stragglers.slice(1)) {
      await service.revealOnBehalf(batch.id);
    }

    const live = await service.getPublicLive();
    expect(live.revealed).toHaveLength(20);
    expect(live.pending).toHaveLength(0);
    expect(new Set(live.revealed.map((entry) => entry.colour.id)).size).toBe(20);

    await service.completeDraw();

    const final = await service.getAdminOverview();
    expect(final.status).toBe('COMPLETED');
    expect(final.counts.revealed).toBe(20);
    expect(final.commitmentHash).toBe(lock.commitmentHash);

    // The published package recomputes to the hash that was committed at lock time.
    const verification = await service.getVerificationPackage();
    expect(verification).not.toBeNull();
    expect(verification!.verified).toBe(true);
    expect(verification!.commitmentHash).toBe(lock.commitmentHash);
    expect(verification!.canonicalFormVersion).toBe('RCC-COMMITMENT-V1');
    expect(verification!.allocations).toHaveLength(20);
    expect(verification!.summary).toMatch(/^VERIFIED/);
  });

  it('notifies subscribers when the draw changes', async () => {
    let calls = 0;
    const unsubscribe = service.subscribe(() => {
      calls += 1;
    });

    await service.lockDraw('key-1');
    expect(calls).toBeGreaterThan(0);

    unsubscribe();
    const afterUnsubscribe = calls;
    await service.openCeremony();
    expect(calls).toBe(afterUnsubscribe);
  });
});
