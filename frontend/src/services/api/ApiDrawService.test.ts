import { afterEach, describe, expect, it, vi } from 'vitest';
import { ApiDrawService } from './ApiDrawService';
import { HttpClient } from './httpClient';
import { DrawApiError } from './DrawApiError';

/**
 * Checks the transport layer in isolation: which endpoint each operation hits, what it sends, and how it
 * classifies failures. The behaviour of the draw itself is the backend's business and is covered by its
 * integration suite; what can only go wrong here is the wiring.
 *
 * `fetch` is stubbed rather than a server started, so these run in milliseconds and pin the contract
 * precisely — a backend rename shows up as a failing expectation on a URL.
 */

interface StubbedCall {
  url: string;
  method: string;
  headers: Record<string, string>;
  body: unknown;
}

function stubFetch(responses: Array<{ status?: number; body?: unknown }>): StubbedCall[] {
  const calls: StubbedCall[] = [];
  let index = 0;

  vi.stubGlobal('fetch', (url: string, init: RequestInit = {}) => {
    calls.push({
      url,
      method: init.method ?? 'GET',
      headers: (init.headers ?? {}) as Record<string, string>,
      body: init.body ? JSON.parse(init.body as string) : undefined,
    });
    const response = responses[Math.min(index, responses.length - 1)];
    index += 1;
    return Promise.resolve({
      ok: (response?.status ?? 200) < 400,
      status: response?.status ?? 200,
      text: () => Promise.resolve(response?.body === undefined ? '' : JSON.stringify(response.body)),
    } as Response);
  });

  return calls;
}

function makeService(credentials: { username: string; password: string } | null = {
  username: 'admin',
  password: 'secret',
}) {
  const http = new HttpClient({
    baseUrl: 'http://api.test',
    adminCredentials: () => credentials,
  });
  return new ApiDrawService(http, 'RCC-2026-001', 'http://api.test', 2000, 'RCC-LEGENDS-2026');
}

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('ApiDrawService', () => {
  it('identifies itself as the real authority', () => {
    expect(makeService().mode).toBe('api');
  });

  it('locks through the admin endpoint and maps the redacted outcome', async () => {
    const calls = stubFetch([{
      body: {
        drawCode: 'RCC-2026-001',
        status: 'LOCKED',
        lockedAt: '2026-08-10T18:00:03.412Z',
        algorithmVersion: 'RCC_SECURE_SHUFFLE_V1',
        allocatedCount: 20,
        unusedColourCount: 0,
        commitmentHash: 'a'.repeat(64),
        commitmentDisplay: 'AAAAAAAA…AAAA',
        alreadyLocked: false,
      },
    }]);

    const result = await makeService().lockDraw('ignored');

    expect(calls[0]!.url).toBe('http://api.test/api/admin/draws/RCC-2026-001/lock');
    expect(calls[0]!.method).toBe('POST');
    expect(calls[0]!.headers.Authorization).toBe('Basic ' + btoa('admin:secret'));

    expect(result.allocatedCount).toBe(20);
    expect(result.commitmentHash).toBe('a'.repeat(64));
    // Nothing colour-shaped can appear here, because the response has no such field.
    expect(JSON.stringify(result)).not.toMatch(/colourId|primaryHex/);
  });

  it('reveals through the team token endpoint, sending no batch id', async () => {
    const calls = stubFetch([{
      body: {
        batchId: 15,
        displayName: '2016 A/L',
        badgeInitials: '16',
        colour: {
          id: 7, colourNumber: 7, name: 'Purple',
          primaryHex: '#6A1B9A', secondaryHex: '#42115F', accentHex: '#FFFFFF',
          frontImageUrl: null, backImageUrl: null,
        },
        firstReveal: true,
        revealedAt: '2026-08-10T18:12:44.108Z',
        method: 'LIVE_SPIN',
      },
    }]);

    const result = await makeService().revealForToken('tok-abc');

    expect(calls[0]!.url).toBe('http://api.test/api/team/tok-abc/reveal');
    expect(calls[0]!.method).toBe('POST');
    // No admin credential on a team call, and no body that could name another batch.
    expect(calls[0]!.headers.Authorization).toBeUndefined();
    expect(calls[0]!.body).toBeUndefined();

    expect(result.colour.name).toBe('Purple');
    expect(result.firstReveal).toBe(true);
    expect(result.method).toBe('LIVE_SPIN');
  });

  it('completes a reveal through the team token endpoint', async () => {
    const calls = stubFetch([{ status: 200 }]);
    await makeService().completeRevealForToken('tok-abc');
    expect(calls[0]!.url).toBe('http://api.test/api/team/tok-abc/reveal/complete');
    expect(calls[0]!.method).toBe('POST');
  });

  it('reveals on behalf through the admin endpoint, without choosing a method', async () => {
    const calls = stubFetch([{
      body: {
        batchId: 16, displayName: '2017 A/L', badgeInitials: '17',
        colour: {
          id: 17, colourNumber: 17, name: 'Black',
          primaryHex: '#141419', secondaryHex: '#000000', accentHex: '#FFFFFF',
          frontImageUrl: null, backImageUrl: null,
        },
        firstReveal: true, revealedAt: '2026-08-10T19:00:00.000Z', method: 'AUTO_REVEAL',
      },
    }]);

    const result = await makeService().revealOnBehalf(16);

    expect(calls[0]!.url)
      .toBe('http://api.test/api/admin/draws/RCC-2026-001/participants/16/reveal');
    expect(calls[0]!.body).toBeUndefined();
    // The server decided AUTO_REVEAL from attendance; the client did not send a preference.
    expect(result.method).toBe('AUTO_REVEAL');
  });

  it('completes an admin reveal through the publish endpoint', async () => {
    const calls = stubFetch([{ body: { drawCode: 'RCC-2026-001-S', status: 'LIVE', participants: [] } }]);

    await makeService().completeRevealOnBehalf(16, 'RCC-2026-001-S');

    expect(calls[0]!.url).toBe(
      'http://api.test/api/admin/draws/RCC-2026-001-S/participants/16/reveal/complete',
    );
    expect(calls[0]!.method).toBe('POST');
  });

  it('issues a team token through the admin endpoint and returns it once', async () => {
    const calls = stubFetch([{
      body: { batchId: 15, token: 'fresh-token', drawPath: '/draw/fresh-token' },
    }]);

    const link = await makeService().issueTeamAccess(15);

    expect(calls[0]!.url)
      .toBe('http://api.test/api/admin/draws/RCC-2026-001/participants/15/issue-token');
    expect(calls[0]!.headers.Authorization).toBeDefined();
    expect(link).toEqual({ batchId: 15, token: 'fresh-token', drawPath: '/draw/fresh-token' });
  });

  it('reads the public feed without a credential', async () => {
    const calls = stubFetch([{
      body: {
        eventName: 'RCC Legends Cricket League 2026',
        drawCode: 'RCC-2026-001',
        status: 'LIVE',
        counts: {
          eligibleBatches: 20, activeColours: 20, ready: 17, notReady: 2, absent: 1,
          allocated: 20, revealed: 0, pending: 20,
        },
        commitmentDisplay: 'AAAAAAAA…AAAA',
        lockedAt: '2026-08-10T18:00:03.412Z',
        revealed: [],
        nowDrawing: [{ batchId: 15, displayName: '2016 A/L' }],
        pending: [{ batchId: 14, displayName: '2015 A/L' }],
      },
    }]);

    const live = await makeService().getPublicLive();

    expect(calls[0]!.url).toBe('http://api.test/api/public/draws/RCC-2026-001/live');
    expect(calls[0]!.headers.Authorization).toBeUndefined();
    expect(live.nowDrawing[0]!.badgeInitials).toBe('16');
    expect(live.batches).toEqual([]);
    // Sealed and mid-spin entries carry identity only.
    expect(JSON.stringify(live.pending)).not.toMatch(/primaryHex/);
    expect(JSON.stringify(live.nowDrawing)).not.toMatch(/primaryHex/);
  });

  it('reads the ceremony-wide public feed without a credential', async () => {
    const calls = stubFetch([{
      body: {
        eventCode: 'RCC-LEGENDS-2026',
        eventName: 'RCC Legends Cricket League 2026',
        eventStatus: 'SENIOR_LIVE',
        activeCategory: 'SENIOR',
        totalRevealed: 0,
        totalAllocated: 20,
        serverTime: '2026-08-10T18:00:00.000Z',
        rounds: [{
          category: 'SENIOR',
          drawCode: 'RCC-2026-001-S',
          roundOrder: 1,
          label: 'ROUND 01',
          status: 'LIVE',
          waitingFor: null,
          live: {
            eventName: 'RCC Legends Cricket League 2026',
            drawCode: 'RCC-2026-001-S',
            status: 'LIVE',
            counts: {
              eligibleBatches: 20, activeColours: 20, ready: 17, notReady: 2, absent: 1,
              allocated: 20, revealed: 0, pending: 20,
            },
            commitmentDisplay: 'AAAAAAAA…AAAA',
            lockedAt: '2026-08-10T18:00:03.412Z',
            revealed: [],
            nowDrawing: [],
            pending: [],
          },
        }],
      },
    }]);

    const ceremony = await makeService().getPublicCeremony();

    expect(calls[0]!.url).toBe('http://api.test/api/public/events/RCC-LEGENDS-2026/live');
    expect(ceremony.rounds).toHaveLength(1);
    expect(ceremony.rounds[0]!.live.batches).toEqual([]);
    expect(ceremony.activeCategory).toBe('SENIOR');
  });

  it('uses an explicit draw code for admin overview when provided', async () => {
    const calls = stubFetch([{
      body: {
        eventName: 'RCC',
        drawCode: 'RCC-2026-001-J',
        status: 'LOCKED',
        counts: {
          eligibleBatches: 10, activeColours: 20, ready: 5, notReady: 5, absent: 0,
          allocated: 10, revealed: 0, pending: 10,
        },
        commitmentHash: null,
        commitmentDisplay: null,
        algorithmVersion: null,
        lockedAt: null,
        startedAt: null,
        completedAt: null,
        cancelledAt: null,
        cancellationReason: null,
        participants: [],
      },
    }]);

    const overview = await makeService().getAdminOverview('RCC-2026-001-J');
    expect(calls[0]!.url).toBe('http://api.test/api/admin/draws/RCC-2026-001-J');
    expect(overview.publicDrawId).toBe('RCC-2026-001-J');
  });

  it('treats a withheld verification package as "not yet", not as a failure', async () => {
    stubFetch([{ status: 409, body: { code: 'DRAW_NOT_COMPLETED', message: 'not yet' } }]);
    await expect(makeService().getVerificationPackage()).resolves.toBeNull();
  });

  it('returns the verification package once published', async () => {
    stubFetch([{
      body: {
        canonicalFormVersion: 'RCC-COMMITMENT-V1',
        drawCode: 'RCC-2026-001',
        lockedAt: '2026-08-10T18:00:03.412Z',
        algorithm: 'RCC_SECURE_SHUFFLE_V1',
        allocations: [{ batchId: 1, colourId: 3 }],
        nonce: 'n'.repeat(43),
        commitmentHash: 'b'.repeat(64),
        canonicalForm: 'RCC-COMMITMENT-V1\n…',
        verified: true,
        summary: 'VERIFIED — allocations are unchanged since the draw was locked.',
      },
    }]);

    const verification = await makeService().getVerificationPackage();
    expect(verification?.verified).toBe(true);
  });

  it('refuses the rehearsal reset, because a real draw is cancelled rather than reset', async () => {
    await expect(makeService().resetToSeed()).rejects.toThrow(/never reset/i);
  });

  // --- failure classification ---

  it('classifies an unreachable backend as offline and retryable', async () => {
    vi.stubGlobal('fetch', () => Promise.reject(new TypeError('Failed to fetch')));

    const failure = await makeService().getPublicLive().catch((cause: unknown) => cause);

    expect(failure).toBeInstanceOf(DrawApiError);
    expect((failure as DrawApiError).kind).toBe('OFFLINE');
    expect((failure as DrawApiError).retryable).toBe(true);
    expect((failure as DrawApiError).teamMessage()).toMatch(/result is safe/i);
  });

  it('classifies a rejected token as an invalid link', async () => {
    stubFetch([{ status: 403, body: { code: 'INVALID_TOKEN', message: 'not recognised' } }]);

    const failure = await makeService().getTeamState('bad').catch((cause: unknown) => cause);

    expect((failure as DrawApiError).kind).toBe('INVALID_TOKEN');
    expect((failure as DrawApiError).retryable).toBe(false);
    expect((failure as DrawApiError).teamMessage()).toMatch(/not recognised/i);
  });

  it('keeps the server wording for a conflict, and does not offer a retry', async () => {
    stubFetch([{ status: 409, body: { code: 'TEAM_NOT_READY', message: 'Not marked ready yet.' } }]);

    const failure = await makeService().revealForToken('tok').catch((cause: unknown) => cause);

    expect((failure as DrawApiError).kind).toBe('CONFLICT');
    expect((failure as DrawApiError).retryable).toBe(false);
    expect((failure as DrawApiError).teamMessage()).toBe('Not marked ready yet.');
  });

  it('treats a server fault as temporary and never implies a new result', async () => {
    stubFetch([{ status: 500, body: { code: 'INTERNAL_ERROR', message: 'boom' } }]);

    const failure = await makeService().getAdminOverview().catch((cause: unknown) => cause);

    expect((failure as DrawApiError).kind).toBe('SERVER');
    expect((failure as DrawApiError).retryable).toBe(true);
    expect((failure as DrawApiError).teamMessage()).toMatch(/result is safe/i);
  });

  it('refuses an admin call with no credential rather than sending an anonymous request', async () => {
    const calls = stubFetch([{ status: 200, body: {} }]);

    const failure = await makeService(null).getAdminOverview().catch((cause: unknown) => cause);

    expect((failure as DrawApiError).kind).toBe('UNAUTHORISED');
    expect(calls).toHaveLength(0);
  });

  // --- polling ---

  it('polls only while something is subscribed', async () => {
    vi.useFakeTimers();
    try {
      const service = makeService();
      let notifications = 0;

      const unsubscribe = service.subscribe(() => {
        notifications += 1;
      });

      vi.advanceTimersByTime(6000);
      expect(notifications).toBeGreaterThanOrEqual(2);

      unsubscribe();
      const afterUnsubscribe = notifications;
      vi.advanceTimersByTime(6000);
      expect(notifications).toBe(afterUnsubscribe);
    } finally {
      vi.useRealTimers();
    }
  });

  it('shares one interval between subscribers', async () => {
    vi.useFakeTimers();
    try {
      const service = makeService();
      let first = 0;
      let second = 0;

      const stopFirst = service.subscribe(() => {
        first += 1;
      });
      const stopSecond = service.subscribe(() => {
        second += 1;
      });

      vi.advanceTimersByTime(4000);

      // Both fired the same number of times, so there is one timer rather than one each.
      expect(first).toBe(second);
      expect(first).toBeGreaterThan(0);

      stopFirst();
      stopSecond();
    } finally {
      vi.useRealTimers();
    }
  });

  // --- COMMITTEE_TEST_ONLY: remove this block with the fairness test ---

  describe('fairness test', () => {
    it('posts to the fairness endpoint as the administrator and returns the server result verbatim', async () => {
      const serverResult = {
        runId: 'run-1',
        ranAt: '2026-08-11T10:00:00Z',
        algorithm: 'RCC_SECURE_SHUFFLE_V1',
        official: false,
        summary: {
          teams: 20,
          coloursOffered: 20,
          coloursUsed: 20,
          uniqueAssignments: 20,
          duplicateColours: 0,
          unassignedTeams: 0,
          validOneToOne: true,
        },
        assignments: [],
        unusedColours: [],
      };
      const calls = stubFetch([{ body: serverResult }]);

      const result = await makeService().runFairnessTest();

      expect(calls[0]!.method).toBe('POST');
      expect(calls[0]!.url).toBe('http://api.test/api/admin/fairness-test/draws/RCC-2026-001');
      expect(calls[0]!.headers.Authorization).toMatch(/^Basic /);
      // Returned untouched: this client must never reorder or re-pair what the engine decided.
      expect(result).toEqual(serverResult);
    });

    it('does not notify subscribers, because nothing about the draw changed', async () => {
      stubFetch([{ body: { runId: 'r', summary: {}, assignments: [], unusedColours: [] } }]);
      const service = makeService();
      let notifications = 0;

      const stop = service.subscribe(() => {
        notifications += 1;
      });
      await service.runFairnessTest();
      stop();

      expect(notifications).toBe(0);
    });
  });
});
