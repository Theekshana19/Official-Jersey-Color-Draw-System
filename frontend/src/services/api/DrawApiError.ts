/**
 * A failure from the API, classified so the UI can say something true about it.
 *
 * A live ceremony cannot show a stack trace or a bare "500". More importantly, it must never phrase a
 * failure in a way that suggests the result might change — a leader who reads "could not get your colour"
 * will reasonably wonder whether spinning again gets a different one. Every message below is written on
 * the assumption that the allocation already exists and is safe.
 */
export type DrawErrorKind =
  | 'OFFLINE'
  | 'TIMEOUT'
  | 'UNAUTHORISED'
  | 'INVALID_TOKEN'
  | 'NOT_FOUND'
  | 'CONFLICT'
  | 'SERVER'
  | 'UNKNOWN';

export class DrawApiError extends Error {
  constructor(
    readonly kind: DrawErrorKind,
    /** The server's stable machine-readable code, when there was one. */
    readonly code: string | null,
    message: string,
    readonly status: number | null = null,
    readonly retryable: boolean = false,
  ) {
    super(message);
    this.name = 'DrawApiError';
  }

  /**
   * Wording for a team leader's phone. Never implies a new result could be produced, and never asks them
   * to do anything that would look like re-drawing.
   */
  teamMessage(): string {
    switch (this.kind) {
      case 'OFFLINE':
      case 'TIMEOUT':
        return 'Connection interrupted. Your official result is safe — reconnect to continue.';
      case 'INVALID_TOKEN':
        return 'This draw link is not recognised. Ask the committee for your link again.';
      case 'CONFLICT':
        return this.message;
      case 'SERVER':
        return 'The draw system is temporarily unavailable. Your official result is safe.';
      default:
        return 'Something went wrong. Your official result is safe — try again.';
    }
  }

  static offline(): DrawApiError {
    return new DrawApiError('OFFLINE', null,
      'Cannot reach the draw system.', null, true);
  }

  static timeout(): DrawApiError {
    return new DrawApiError('TIMEOUT', null,
      'The draw system did not respond in time.', null, true);
  }
}

export function isDrawApiError(value: unknown): value is DrawApiError {
  return value instanceof DrawApiError;
}
