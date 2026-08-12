import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { DrawEventStream } from './DrawEventStream';
import type { DrawLiveEvent, LiveConnectionState } from '../contracts/DrawService';

/**
 * The sequence logic, which is the part of Phase 5 that can go quietly wrong.
 *
 * A dropped or duplicated frame that gets applied leaves the screen confidently incorrect for the rest of the
 * ceremony, and nobody notices until the results wall disagrees with the room. So these tests are less about
 * the socket than about the three decisions the stream makes: ignore, apply, or ask for the truth.
 */

/** A controllable stand-in for the browser's WebSocket. */
class FakeSocket {
  static instances: FakeSocket[] = [];

  static readonly OPEN = 1;

  readyState = 0;
  sent: string[] = [];
  closed = false;

  onopen: (() => void) | null = null;
  onmessage: ((event: { data: unknown }) => void) | null = null;
  onerror: (() => void) | null = null;
  onclose: (() => void) | null = null;

  constructor(readonly url: string) {
    FakeSocket.instances.push(this);
  }

  send(frame: string): void {
    this.sent.push(frame);
  }

  close(): void {
    this.closed = true;
    this.readyState = 3;
    this.onclose?.();
  }

  // --- test helpers ---

  open(): void {
    this.readyState = FakeSocket.OPEN;
    this.onopen?.();
  }

  deliver(payload: unknown): void {
    this.onmessage?.({ data: JSON.stringify(payload) });
  }

  dropConnection(): void {
    this.readyState = 3;
    this.onclose?.();
  }
}

function event(sequenceNumber: number, eventType = 'TEAM_REVEALED'): Record<string, unknown> {
  return {
    eventId: `e-${sequenceNumber}`,
    drawCode: 'RCC-2026-001',
    eventType,
    sequenceNumber,
    occurredAt: '2026-08-10T18:00:00.000Z',
    payload: { batchId: sequenceNumber },
  };
}

interface Harness {
  stream: DrawEventStream;
  applied: DrawLiveEvent[];
  resyncs: string[];
  states: LiveConnectionState[];
  socket: () => FakeSocket;
}

function harness(): Harness {
  const applied: DrawLiveEvent[] = [];
  const resyncs: string[] = [];
  const states: LiveConnectionState[] = [];

  const stream = new DrawEventStream({
    apiBaseUrl: 'http://api.test',
    drawCode: 'RCC-2026-001',
    onEvent: (e) => applied.push(e),
    onResyncRequired: (reason) => resyncs.push(reason),
    onConnectionChange: (state) => states.push(state),
  });

  return {
    stream,
    applied,
    resyncs,
    states,
    socket: () => FakeSocket.instances[FakeSocket.instances.length - 1]!,
  };
}

beforeEach(() => {
  FakeSocket.instances = [];
  vi.stubGlobal('WebSocket', FakeSocket);
});

afterEach(() => {
  vi.unstubAllGlobals();
  vi.useRealTimers();
});

describe('DrawEventStream', () => {
  it('connects to the draw-scoped websocket URL, switching the scheme', () => {
    const h = harness();
    h.stream.start();

    expect(h.socket().url).toBe('ws://api.test/ws/draw/RCC-2026-001');
    h.stream.stop();
  });

  it('connects to the event-scoped websocket when scope is event', () => {
    const applied: DrawLiveEvent[] = [];
    const resyncs: string[] = [];
    const stream = new DrawEventStream({
      apiBaseUrl: 'http://api.test',
      drawCode: 'RCC-LEGENDS-2026',
      scope: 'event',
      onEvent: (e) => applied.push(e),
      onResyncRequired: (reason) => resyncs.push(reason),
      onConnectionChange: () => {},
    });
    stream.start();
    expect(FakeSocket.instances.at(-1)!.url).toBe('ws://api.test/ws/event/RCC-LEGENDS-2026');

    FakeSocket.instances.at(-1)!.open();
    FakeSocket.instances.at(-1)!.deliver(event(101));
    FakeSocket.instances.at(-1)!.deliver(event(104));

    // Event scope ignores gaps: every frame is delivered and every frame asks for a REST resync.
    expect(applied.map((e) => e.sequenceNumber)).toEqual([101, 104]);
    expect(resyncs).toEqual(['connected', 'gap', 'gap']);
    stream.stop();
  });

  it('asks for a REST resync as soon as it connects, before applying anything', () => {
    const h = harness();
    h.stream.start();
    h.socket().open();

    // The snapshot establishes truth; the stream only accelerates it afterwards.
    expect(h.resyncs).toEqual(['connected']);
    expect(h.applied).toHaveLength(0);
    h.stream.stop();
  });

  it('reports connection state transitions', () => {
    const h = harness();
    h.stream.start();
    expect(h.states).toEqual(['CONNECTING']);

    h.socket().open();
    expect(h.states).toEqual(['CONNECTING', 'CONNECTED']);

    h.stream.stop();
    expect(h.states.at(-1)).toBe('OFFLINE');
  });

  it('applies consecutive events in order', () => {
    const h = harness();
    h.stream.start();
    h.socket().open();
    h.socket().deliver({ drawCode: 'RCC-2026-001', currentSequence: 100, serverTime: 'x', note: '' });

    h.socket().deliver(event(101));
    h.socket().deliver(event(102));
    h.socket().deliver(event(103));

    expect(h.applied.map((e) => e.sequenceNumber)).toEqual([101, 102, 103]);
    expect(h.resyncs).toEqual(['connected']);
    h.stream.stop();
  });

  it('ignores a duplicate delivery', () => {
    const h = harness();
    h.stream.start();
    h.socket().open();
    h.socket().deliver({ currentSequence: 100 });

    h.socket().deliver(event(101));
    h.socket().deliver(event(101));
    h.socket().deliver(event(101));

    expect(h.applied.map((e) => e.sequenceNumber)).toEqual([101]);
    h.stream.stop();
  });

  it('ignores an out-of-order redelivery of something already applied', () => {
    const h = harness();
    h.stream.start();
    h.socket().open();
    h.socket().deliver({ currentSequence: 100 });

    h.socket().deliver(event(101));
    h.socket().deliver(event(102));
    h.socket().deliver(event(101)); // late arrival of an older frame

    expect(h.applied.map((e) => e.sequenceNumber)).toEqual([101, 102]);
    h.stream.stop();
  });

  it('does not guess at a gap — it asks for a resync and rebases', () => {
    const h = harness();
    h.stream.start();
    h.socket().open();
    h.socket().deliver({ currentSequence: 100 });

    h.socket().deliver(event(101));
    h.socket().deliver(event(104)); // 102 and 103 were missed

    // The skipped event is deliberately NOT applied: inventing the intermediate state is how a UI ends up
    // confidently wrong.
    expect(h.applied.map((e) => e.sequenceNumber)).toEqual([101]);
    expect(h.resyncs).toEqual(['connected', 'gap']);

    // Rebased to 104, so the next consecutive event applies normally.
    h.socket().deliver(event(105));
    expect(h.applied.map((e) => e.sequenceNumber)).toEqual([101, 105]);
    h.stream.stop();
  });

  it('resyncs rather than applying an event when it has no baseline yet', () => {
    const h = harness();
    h.stream.start();
    h.socket().open();
    // No HELLO seen — an event arrives that cannot be placed.
    h.socket().deliver(event(500));

    expect(h.applied).toHaveLength(0);
    expect(h.resyncs).toEqual(['connected', 'gap']);
    h.stream.stop();
  });

  it('lets a caller rebase from a REST snapshot', () => {
    const h = harness();
    h.stream.start();
    h.socket().open();
    h.socket().deliver({ currentSequence: 100 });

    h.stream.rebaseTo(200);
    h.socket().deliver(event(150)); // older than the snapshot the screen already reflects
    expect(h.applied).toHaveLength(0);

    h.socket().deliver(event(201));
    expect(h.applied.map((e) => e.sequenceNumber)).toEqual([201]);
    h.stream.stop();
  });

  it('ignores frames that are not events', () => {
    const h = harness();
    h.stream.start();
    h.socket().open();
    h.socket().deliver({ currentSequence: 10 });
    h.socket().deliver({ eventType: 'PONG', serverTime: 'x' });
    h.socket().deliver({ nonsense: true });
    h.socket().onmessage?.({ data: 'not json at all' });
    h.socket().onmessage?.({ data: 42 });

    expect(h.applied).toHaveLength(0);
    h.stream.stop();
  });

  // --- reconnection ---

  it('reconnects with backoff and resyncs again on the new connection', () => {
    vi.useFakeTimers();
    const h = harness();
    h.stream.start();
    h.socket().open();
    expect(h.resyncs).toEqual(['connected']);

    h.socket().dropConnection();
    expect(h.states.at(-1)).toBe('RECONNECTING');

    // Backoff: nothing reconnects immediately.
    expect(FakeSocket.instances).toHaveLength(1);
    vi.advanceTimersByTime(1000);
    expect(FakeSocket.instances).toHaveLength(2);

    h.socket().open();
    // A reconnect always re-reads the snapshot rather than trusting what it has.
    expect(h.resyncs).toEqual(['connected', 'reconnected']);
    h.stream.stop();
  });

  it('backs off further on repeated failures, and caps the delay', () => {
    vi.useFakeTimers();
    const h = harness();
    h.stream.start();

    // Fail repeatedly without ever opening.
    for (let attempt = 0; attempt < 8; attempt++) {
      h.socket().dropConnection();
      vi.advanceTimersByTime(15_000);
    }

    // It kept trying — no give-up state — and made a bounded number of attempts rather than a tight loop.
    expect(FakeSocket.instances.length).toBeGreaterThanOrEqual(5);
    expect(FakeSocket.instances.length).toBeLessThanOrEqual(12);
    h.stream.stop();
  });

  it('stops trying once stopped, and does not reconnect afterwards', () => {
    vi.useFakeTimers();
    const h = harness();
    h.stream.start();
    h.socket().open();

    h.stream.stop();
    const attemptsAtStop = FakeSocket.instances.length;
    vi.advanceTimersByTime(60_000);

    expect(FakeSocket.instances).toHaveLength(attemptsAtStop);
    expect(h.states.at(-1)).toBe('OFFLINE');
  });

  // --- team identification ---

  it('sends IDENTIFY on connect and again after reconnecting', () => {
    vi.useFakeTimers();
    const h = harness();
    h.stream.identifyAs('tok-123');
    h.stream.start();
    h.socket().open();

    expect(JSON.parse(h.socket().sent[0]!)).toEqual({ type: 'IDENTIFY', token: 'tok-123' });

    h.socket().dropConnection();
    vi.advanceTimersByTime(1000);
    h.socket().open();

    // Presence has to survive a reconnect, so the token is re-sent rather than assumed remembered.
    expect(JSON.parse(h.socket().sent[0]!)).toEqual({ type: 'IDENTIFY', token: 'tok-123' });
    h.stream.stop();
  });

  it('pings periodically to keep an idle socket alive', () => {
    vi.useFakeTimers();
    const h = harness();
    h.stream.start();
    h.socket().open();

    vi.advanceTimersByTime(65_000);

    const pings = h.socket().sent.filter((frame) => JSON.parse(frame).type === 'PING');
    expect(pings.length).toBeGreaterThanOrEqual(2);
    h.stream.stop();
  });
});
