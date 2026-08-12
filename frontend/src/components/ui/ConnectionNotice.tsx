import type { DrawApiError } from '@/services/api/DrawApiError';

/**
 * The banner shown when the draw system cannot be reached.
 *
 * Two rules for the wording, both of which matter more than they look:
 *
 * 1. It says the result is safe. A leader reading "couldn't get your colour" will reasonably wonder whether
 *    trying again produces a different one, and that doubt is the thing this whole product exists to
 *    prevent.
 * 2. It never offers an action that resembles re-drawing. "Try again" retries the same read; nothing here
 *    can create an allocation.
 */
export function ConnectionNotice({
  failure,
  onRetry,
  audience = 'admin',
  busy = false,
}: {
  failure: DrawApiError | null;
  onRetry?: () => void;
  audience?: 'admin' | 'team' | 'projector';
  busy?: boolean;
}) {
  if (!failure) return null;

  const heading =
    failure.kind === 'OFFLINE' || failure.kind === 'TIMEOUT'
      ? 'Connection interrupted'
      : failure.kind === 'INVALID_TOKEN'
        ? 'Link not recognised'
        : failure.kind === 'UNAUTHORISED'
          ? 'Sign-in required'
          : failure.kind === 'SERVER'
            ? 'Draw system unavailable'
            : 'Something went wrong';

  const body = audience === 'team' ? failure.teamMessage() : failure.message;

  return (
    <div className={`notice notice--${failure.kind.toLowerCase()}`} role="alert">
      <p className="notice__heading">{heading}</p>
      <p className="notice__body">{body}</p>
      {audience !== 'team' && failure.kind !== 'CONFLICT' && (
        <p className="notice__reassurance">
          Nothing about the draw has changed. Allocations are held by the server.
        </p>
      )}
      {onRetry && (
        <button type="button" className="button button--ghost button--small" onClick={onRetry} disabled={busy}>
          {busy ? 'Retrying…' : 'Try again'}
        </button>
      )}
    </div>
  );
}

/**
 * A quieter version for a screen that already has usable data on it — a dropped poll should not blank a
 * projector mid-ceremony, so the last known state stays and this sits on top.
 */
export function StaleDataNotice({ failure }: { failure: DrawApiError | null }) {
  if (!failure) return null;
  return (
    <div className="stale-badge" role="status">
      Reconnecting… showing last known state
    </div>
  );
}
