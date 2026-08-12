import { DrawApiError, type DrawErrorKind } from './DrawApiError';

/**
 * The only place in the frontend that calls `fetch`.
 *
 * Components never touch the network: they go through `DrawService`, which goes through `ApiDrawService`,
 * which comes here. That keeps transport concerns — headers, timeouts, credentials, error classification —
 * out of the UI entirely, and means the projector and the team phone cannot accidentally acquire their own
 * slightly different error handling.
 */

export interface AdminCredentials {
  username: string;
  password: string;
}

export interface HttpClientOptions {
  baseUrl: string;
  /** Supplied lazily so credentials are read at request time, not captured at construction. */
  adminCredentials: () => AdminCredentials | null;
  timeoutMs?: number;
}

export interface RequestOptions {
  method?: 'GET' | 'POST' | 'PUT';
  body?: unknown;
  /** Attach the administrator credential. Team and public calls must not. */
  admin?: boolean;
  signal?: AbortSignal;
}

const DEFAULT_TIMEOUT_MS = 10_000;

export class HttpClient {
  private readonly baseUrl: string;
  private readonly adminCredentials: () => AdminCredentials | null;
  private readonly timeoutMs: number;

  constructor(options: HttpClientOptions) {
    this.baseUrl = options.baseUrl.replace(/\/+$/, '');
    this.adminCredentials = options.adminCredentials;
    this.timeoutMs = options.timeoutMs ?? DEFAULT_TIMEOUT_MS;
  }

  async request<T>(path: string, options: RequestOptions = {}): Promise<T> {
    const { method = 'GET', body, admin = false } = options;

    const headers: Record<string, string> = { Accept: 'application/json' };
    if (body !== undefined) {
      headers['Content-Type'] = 'application/json';
    }
    if (admin) {
      const credentials = this.adminCredentials();
      if (!credentials) {
        throw new DrawApiError('UNAUTHORISED', 'NO_CREDENTIALS',
          'Administrator sign-in is required.', 401, false);
      }
      // Basic auth, held in memory only. See AdminCredentialsProvider for why it is never persisted.
      headers.Authorization =
        'Basic ' + btoa(`${credentials.username}:${credentials.password}`);
    }

    // A hung request during a ceremony is worse than a failed one: the operator needs to know quickly.
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), this.timeoutMs);
    const signal = options.signal
      ? anySignal([options.signal, controller.signal])
      : controller.signal;

    let response: Response;
    try {
      response = await fetch(`${this.baseUrl}${path}`, {
        method,
        headers,
        signal,
        ...(body !== undefined ? { body: JSON.stringify(body) } : {}),
      });
    } catch (cause) {
      clearTimeout(timer);
      if (controller.signal.aborted) {
        throw DrawApiError.timeout();
      }
      if (options.signal?.aborted) {
        throw new DrawApiError('UNKNOWN', 'CANCELLED', 'Request cancelled.', null, false);
      }
      throw DrawApiError.offline();
    }
    clearTimeout(timer);

    const text = await response.text();

    if (!response.ok) {
      throw toApiError(response.status, text);
    }
    if (!text) {
      return undefined as T;
    }
    try {
      return JSON.parse(text) as T;
    } catch {
      throw new DrawApiError('SERVER', 'BAD_RESPONSE',
        'The draw system returned a response that could not be read.', response.status, true);
    }
  }
}

/**
 * Maps an HTTP failure onto something the UI can act on, preferring the server's own `code` and `message`
 * — those are written for humans and are already safe to show.
 */
function toApiError(status: number, rawBody: string): DrawApiError {
  let code: string | null = null;
  let message: string | null = null;
  try {
    const parsed = JSON.parse(rawBody) as { code?: string; message?: string };
    code = parsed.code ?? null;
    message = parsed.message ?? null;
  } catch {
    // Not a JSON error body; fall back to status-based wording.
  }

  const kind: DrawErrorKind =
    code === 'INVALID_TOKEN' ? 'INVALID_TOKEN'
      : status === 401 ? 'UNAUTHORISED'
        : status === 403 ? (code ? 'INVALID_TOKEN' : 'UNAUTHORISED')
          : status === 404 ? 'NOT_FOUND'
            : status === 409 ? 'CONFLICT'
              : status >= 500 ? 'SERVER'
                : 'UNKNOWN';

  // A 5xx may pass; a 409 will not — the state genuinely conflicts and retrying changes nothing.
  const retryable = kind === 'SERVER';

  return new DrawApiError(kind, code,
    message ?? defaultMessageFor(kind), status, retryable);
}

function defaultMessageFor(kind: DrawErrorKind): string {
  switch (kind) {
    case 'UNAUTHORISED':
      return 'Administrator sign-in is required.';
    case 'INVALID_TOKEN':
      return 'This draw link is not recognised.';
    case 'NOT_FOUND':
      return 'That draw could not be found.';
    case 'CONFLICT':
      return 'That action is not allowed in the current state of the draw.';
    case 'SERVER':
      return 'The draw system is temporarily unavailable.';
    default:
      return 'Something went wrong.';
  }
}

/** `AbortSignal.any` is not available everywhere yet, so combine manually. */
function anySignal(signals: AbortSignal[]): AbortSignal {
  const controller = new AbortController();
  for (const signal of signals) {
    if (signal.aborted) {
      controller.abort();
      break;
    }
    signal.addEventListener('abort', () => controller.abort(), { once: true });
  }
  return controller.signal;
}
