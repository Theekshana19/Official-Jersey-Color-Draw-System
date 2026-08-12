import type { DrawLiveEvent, LiveConnectionState } from '../contracts/DrawService';

/**
 * The live WebSocket connection, and the sequence bookkeeping that makes it safe to trust.
 *
 * <h2>Why sequence numbers matter more than the events</h2>
 *
 * A WebSocket over venue wifi will drop, reconnect, and occasionally deliver something twice. If the UI
 * applied every frame it received as an increment to local state, any of those would leave the screen
 * quietly wrong for the rest of the ceremony — and nobody would know until the results wall disagreed with
 * the room.
 *
 * So this class never tries to be clever about missing data. It tracks the last sequence number it has seen
 * and does exactly three things:
 *
 * - **older or equal** → ignore. A duplicate delivery changes nothing.
 * - **exactly the next one** → pass it on. The consumer may apply it directly.
 * - **a gap** → do not guess. Ask for a REST resynchronisation and rebase.
 *
 * The same applies on every connect: the baseline comes from a REST snapshot, not from replaying history.
 * MSSQL remains the only source of truth, and this is a delivery accelerator on top of it.
 */

export interface DrawEventStreamOptions {
  /** Base REST URL, e.g. `http://localhost:8080`. The scheme is switched to ws/wss. */
  apiBaseUrl: string;
  /**
   * Draw code when `scope` is `'draw'`; event code when `scope` is `'event'`.
   * Kept as `drawCode` for call-site compatibility with the draw-scoped constructor path.
   */
  drawCode: string;
  /**
   * `'draw'` → `/ws/draw/{code}` with strict sequence gap handling.
   * `'event'` → `/ws/event/{code}`; every frame is delivered and every frame resyncs (ceremony bus).
   */
  scope?: 'draw' | 'event';
  /** An in-order event the consumer may apply directly. */
  onEvent: (event: DrawLiveEvent) => void;
  /** Fired on connect and whenever a gap is detected: re-read the REST snapshot. */
  onResyncRequired: (reason: 'connected' | 'gap' | 'reconnected') => void;
  onConnectionChange: (state: LiveConnectionState) => void;
}

const INITIAL_RETRY_MS = 500;
const MAX_RETRY_MS = 10_000;
/** Long enough to survive a phone's screen turning off, short enough that a dead socket is noticed. */
const PING_INTERVAL_MS = 20_000;

export class DrawEventStream {
  private readonly options: DrawEventStreamOptions;
  private socket: WebSocket | null = null;
  private retryDelayMs = INITIAL_RETRY_MS;
  private retryTimer: ReturnType<typeof setTimeout> | null = null;
  private pingTimer: ReturnType<typeof setInterval> | null = null;
  private stopped = true;

  /** Highest sequence number applied. `null` until a baseline is established. */
  private lastSequence: number | null = null;
  private identifyToken: string | null = null;
  private connectionState: LiveConnectionState = 'OFFLINE';
  private hasConnectedBefore = false;

  constructor(options: DrawEventStreamOptions) {
    this.options = options;
  }

  start(): void {
    if (!this.stopped) return;
    this.stopped = false;
    this.open();
  }

  stop(): void {
    this.stopped = true;
    this.clearTimers();
    const socket = this.socket;
    this.socket = null;
    if (socket) {
      // Remove handlers first, so closing does not schedule a reconnect.
      socket.onopen = null;
      socket.onmessage = null;
      socket.onerror = null;
      socket.onclose = null;
      try {
        socket.close();
      } catch {
        // Already closing.
      }
    }
    this.setConnectionState('OFFLINE');
  }

  /**
   * Attaches a team token so the server can attribute this connection to a batch and the admin can see who
   * is on the system. Sent on every (re)connect, so presence survives a reconnect.
   */
  identifyAs(token: string): void {
    this.identifyToken = token;
    this.sendIdentify();
  }

  /**
   * Sets the baseline from whatever the REST snapshot was consistent with.
   *
   * Called after a resync completes. Everything at or below this number has been accounted for by the
   * snapshot, so replaying it would double-apply.
   */
  rebaseTo(sequence: number): void {
    this.lastSequence = sequence;
  }

  get state(): LiveConnectionState {
    return this.connectionState;
  }

  // --- internals ---

  private open(): void {
    if (this.stopped) return;

    this.setConnectionState(this.hasConnectedBefore ? 'RECONNECTING' : 'CONNECTING');

    let socket: WebSocket;
    try {
      socket = new WebSocket(this.websocketUrl());
    } catch {
      this.scheduleRetry();
      return;
    }
    this.socket = socket;

    socket.onopen = () => {
      this.retryDelayMs = INITIAL_RETRY_MS;
      this.setConnectionState('CONNECTED');
      this.sendIdentify();
      this.startPinging();
      // Always resync on connect. The snapshot, not the stream, establishes what is true.
      this.options.onResyncRequired(this.hasConnectedBefore ? 'reconnected' : 'connected');
      this.hasConnectedBefore = true;
    };

    socket.onmessage = (message) => this.handleFrame(message.data);

    socket.onerror = () => {
      // `onclose` always follows, and that is where the retry is scheduled.
    };

    socket.onclose = () => {
      this.stopPinging();
      if (this.stopped) return;
      this.setConnectionState('RECONNECTING');
      this.scheduleRetry();
    };
  }

  private handleFrame(raw: unknown): void {
    if (typeof raw !== 'string') return;

    let frame: Record<string, unknown>;
    try {
      frame = JSON.parse(raw) as Record<string, unknown>;
    } catch {
      return;
    }

    // The server's greeting: tells us where it is, so a client joining mid-ceremony has a baseline.
    if (typeof frame.currentSequence === 'number') {
      if (this.lastSequence === null) {
        this.lastSequence = frame.currentSequence;
      }
      return;
    }

    if (frame.eventType === 'PONG') return;

    const sequence = frame.sequenceNumber;
    if (typeof sequence !== 'number' || typeof frame.eventType !== 'string') return;

    const event = frame as unknown as DrawLiveEvent;

    // Event-scoped bus carries Senior then Junior sequences that are not a single contiguous stream.
    // Always deliver (so TEAM_REVEALED still drives the spotlight) and always resync from REST.
    if (this.isEventScope()) {
      this.lastSequence = sequence;
      this.options.onEvent(event);
      this.options.onResyncRequired('gap');
      return;
    }

    if (this.lastSequence === null) {
      // No baseline yet: adopt this one and resync rather than applying an event we cannot place.
      this.lastSequence = sequence;
      this.options.onResyncRequired('gap');
      return;
    }

    if (sequence <= this.lastSequence) {
      return; // Duplicate or out-of-order redelivery. Already accounted for.
    }

    if (sequence > this.lastSequence + 1) {
      // Something was missed. Guessing the intermediate state is exactly how a UI ends up confidently
      // wrong, so ask for the truth instead.
      this.lastSequence = sequence;
      this.options.onResyncRequired('gap');
      return;
    }

    this.lastSequence = sequence;
    this.options.onEvent(event);
  }

  private sendIdentify(): void {
    if (!this.identifyToken || this.socket?.readyState !== WebSocket.OPEN) return;
    try {
      this.socket.send(JSON.stringify({ type: 'IDENTIFY', token: this.identifyToken }));
    } catch {
      // The close handler will deal with it.
    }
  }

  private startPinging(): void {
    this.stopPinging();
    this.pingTimer = setInterval(() => {
      if (this.socket?.readyState !== WebSocket.OPEN) return;
      try {
        this.socket.send(JSON.stringify({ type: 'PING' }));
      } catch {
        // Ignored; the close handler reconnects.
      }
    }, PING_INTERVAL_MS);
  }

  private stopPinging(): void {
    if (this.pingTimer !== null) {
      clearInterval(this.pingTimer);
      this.pingTimer = null;
    }
  }

  /** Bounded exponential backoff with jitter, so twenty phones reconnecting do not arrive in lockstep. */
  private scheduleRetry(): void {
    if (this.stopped || this.retryTimer !== null) return;
    const jitter = Math.random() * 0.3 + 0.85;
    const delay = Math.min(this.retryDelayMs * jitter, MAX_RETRY_MS);
    this.retryTimer = setTimeout(() => {
      this.retryTimer = null;
      this.retryDelayMs = Math.min(this.retryDelayMs * 2, MAX_RETRY_MS);
      this.open();
    }, delay);
  }

  private clearTimers(): void {
    if (this.retryTimer !== null) {
      clearTimeout(this.retryTimer);
      this.retryTimer = null;
    }
    this.stopPinging();
  }

  private setConnectionState(state: LiveConnectionState): void {
    if (this.connectionState === state) return;
    this.connectionState = state;
    this.options.onConnectionChange(state);
  }

  private isEventScope(): boolean {
    return (this.options.scope ?? 'draw') === 'event';
  }

  private websocketUrl(): string {
    const base = this.options.apiBaseUrl.replace(/^http/, 'ws').replace(/\/+$/, '');
    const path = this.isEventScope() ? 'event' : 'draw';
    return `${base}/ws/${path}/${encodeURIComponent(this.options.drawCode)}`;
  }
}
