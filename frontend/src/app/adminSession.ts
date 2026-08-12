import { useCallback, useEffect, useState } from 'react';
import type { AdminCredentials } from '@/services/api/httpClient';

/**
 * The administrator credential, held in memory for the life of the tab and nowhere else.
 *
 * Deliberately not `localStorage` or `sessionStorage`: the control centre runs on a laptop at a public
 * event, and a credential written to disk outlives the ceremony and survives someone else opening the
 * browser. Signing in again after a refresh is a small cost for that.
 *
 * This is Phase 4's minimum viable authentication. Real accounts and roles come later; the shape here is
 * already the one a token-based session would slot into.
 */

let credentials: AdminCredentials | null = null;
const listeners = new Set<() => void>();

export function getAdminCredentials(): AdminCredentials | null {
  return credentials;
}

export function setAdminCredentials(next: AdminCredentials | null): void {
  credentials = next;
  for (const listener of [...listeners]) listener();
}

export function clearAdminCredentials(): void {
  setAdminCredentials(null);
}

function subscribe(listener: () => void): () => void {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

/** Re-renders when the credential is set or cleared. */
export function useAdminSession(): {
  signedIn: boolean;
  username: string | null;
  signIn: (credentials: AdminCredentials) => void;
  signOut: () => void;
} {
  const [current, setCurrent] = useState<AdminCredentials | null>(credentials);

  useEffect(() => subscribe(() => setCurrent(getAdminCredentials())), []);

  const signIn = useCallback((next: AdminCredentials) => setAdminCredentials(next), []);
  const signOut = useCallback(() => clearAdminCredentials(), []);

  return {
    signedIn: current !== null,
    username: current?.username ?? null,
    signIn,
    signOut,
  };
}
