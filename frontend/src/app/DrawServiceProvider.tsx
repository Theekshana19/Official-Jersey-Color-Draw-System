import { createContext, useCallback, useContext, useEffect, useRef, useState } from 'react';
import type { ReactNode } from 'react';
import type { DrawService, LiveConnectionState } from '@/services/contracts/DrawService';
import { ApiDrawService } from '@/services/api/ApiDrawService';
import { HttpClient } from '@/services/api/httpClient';
import { DrawApiError, isDrawApiError } from '@/services/api/DrawApiError';
import { appConfig } from './config';
import { getAdminCredentials } from './adminSession';

const DrawServiceContext = createContext<DrawService | null>(null);

function createApiService(): DrawService {
  // Credentials are read at request time, not captured here, so signing in mid-session works.
  const http = new HttpClient({
    baseUrl: appConfig.apiBaseUrl,
    adminCredentials: getAdminCredentials,
  });
  return new ApiDrawService(
    http,
    appConfig.drawCode,
    appConfig.apiBaseUrl,
    20_000,
    appConfig.eventCode,
  );
}

/**
 * Whether this build contains the mock at all.
 *
 * Read straight from `import.meta.env` rather than through `appConfig`, because Vite substitutes the literal
 * at build time. That turns the guard below into `if (false)`, so the bundler eliminates the branch, the
 * dynamic import with it, and `MockDrawService` and its seed data are never emitted into a real build. Going
 * through `appConfig.mode` would leave a runtime check the bundler cannot see through, and the mock would ship.
 */
const MOCK_AVAILABLE = import.meta.env.VITE_DRAW_MODE === 'mock';

/**
 * Chooses the authority for this session.
 *
 * The real API is the default and is constructed synchronously. Mock mode has to be asked for explicitly with
 * `VITE_DRAW_MODE=mock`, so a missing or mistyped environment variable can never leave a ceremony quietly
 * running against browser storage — it fails to reach a backend instead, loudly.
 */
export function DrawServiceProvider({ children }: { children: ReactNode }) {
  const [service, setService] = useState<DrawService | null>(
    MOCK_AVAILABLE && appConfig.mode === 'mock' ? null : createApiService,
  );

  useEffect(() => {
    if (!MOCK_AVAILABLE || appConfig.mode !== 'mock') return;
    let cancelled = false;
    void import('@/services/mock/MockDrawService').then((module) => {
      if (!cancelled) setService(new module.MockDrawService());
    });
    return () => {
      cancelled = true;
    };
  }, []);

  // Only reachable in mock mode, for the moment it takes to fetch that chunk.
  if (!service) {
    return null;
  }

  return <DrawServiceContext.Provider value={service}>{children}</DrawServiceContext.Provider>;
}

export function useDrawService(): DrawService {
  const service = useContext(DrawServiceContext);
  if (!service) throw new Error('useDrawService must be used inside a DrawServiceProvider');
  return service;
}

/**
 * Observes the live connection.
 *
 * For display only. A lost socket must never stop a leader spinning, because the reveal is a REST call — so
 * nothing in the UI is allowed to gate an action on this value.
 */
export function useLiveConnection(): LiveConnectionState {
  const service = useDrawService();
  const [state, setState] = useState<LiveConnectionState>('CONNECTING');

  useEffect(() => service.subscribeToConnection(setState), [service]);

  return state;
}

export interface Resource<T> {
  data: T | null;
  error: string | null;
  /** The classified failure, when the cause was an API error, so views can choose wording. */
  failure: DrawApiError | null;
  loading: boolean;
  reload: () => void;
}

function classify(cause: unknown): { message: string; failure: DrawApiError | null } {
  if (isDrawApiError(cause)) {
    return { message: cause.message, failure: cause };
  }
  return {
    message: cause instanceof Error ? cause.message : 'Something went wrong.',
    failure: null,
  };
}

/**
 * Loads something through `DrawService` and reloads whenever the draw state changes — including
 * when the change came from another browser tab.
 *
 * That subscription is standing in for the WebSocket. It is what makes the three surfaces feel
 * live on one laptop: the admin locks the draw in one tab and the team and projector tabs update
 * without being touched.
 */
export function useDrawResource<T>(loader: (service: DrawService) => Promise<T>): Resource<T> {
  const service = useDrawService();
  const [data, setData] = useState<T | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [failure, setFailure] = useState<DrawApiError | null>(null);
  const [loading, setLoading] = useState(true);

  const loaderRef = useRef(loader);
  loaderRef.current = loader;

  const reload = useCallback(() => {
    let cancelled = false;
    loaderRef
      .current(service)
      .then((result) => {
        if (cancelled) return;
        setData(result);
        setError(null);
        setFailure(null);
      })
      .catch((cause: unknown) => {
        if (cancelled) return;
        const classified = classify(cause);
        setError(classified.message);
        setFailure(classified.failure);
        // `data` is deliberately left in place. A dropped poll during a ceremony should not blank the
        // screen — the last known state stays visible with a connection warning over it.
      })
      .finally(() => {
        if (!cancelled) setLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [service]);

  useEffect(() => {
    const cancel = reload();
    const unsubscribe = service.subscribe(() => reload());
    return () => {
      cancel();
      unsubscribe();
    };
  }, [service, reload]);

  return { data, error, failure, loading, reload };
}

/**
 * Runs a mutation, tracks a pending flag, and never leaves a button stuck.
 *
 * `busy` is what the important actions — lock, spin, complete, admin reveal — key their disabled state
 * off, so a double click cannot produce a second request. The backend is idempotent anyway; this stops the
 * operator wondering whether it took.
 */
export function useDrawAction(): {
  run: <T>(action: (service: DrawService) => Promise<T>) => Promise<T | undefined>;
  busy: boolean;
  error: string | null;
  failure: DrawApiError | null;
  clearError: () => void;
} {
  const service = useDrawService();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [failure, setFailure] = useState<DrawApiError | null>(null);

  const inFlight = useRef(false);

  const run = useCallback(
    async <T,>(action: (service: DrawService) => Promise<T>): Promise<T | undefined> => {
      // Guards against a second call slipping through before React has re-rendered the disabled button.
      if (inFlight.current) return undefined;
      inFlight.current = true;
      setBusy(true);
      setError(null);
      setFailure(null);
      try {
        return await action(service);
      } catch (cause: unknown) {
        const classified = classify(cause);
        setError(classified.message);
        setFailure(classified.failure);
        return undefined;
      } finally {
        inFlight.current = false;
        setBusy(false);
      }
    },
    [service],
  );

  return { run, busy, error, failure, clearError: () => setError(null) };
}
