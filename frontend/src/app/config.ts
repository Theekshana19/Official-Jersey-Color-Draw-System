/**
 * Runtime configuration, read once from Vite's environment.
 *
 * `mock` mode exists for isolated frontend work and for demos with no backend running. It is not the
 * authority for anything: when `VITE_DRAW_MODE` is unset the application uses the real API, so forgetting
 * to configure something cannot silently leave a ceremony running against browser storage.
 */

export type DrawMode = 'api' | 'mock';

export interface AppConfig {
  mode: DrawMode;
  apiBaseUrl: string;
  drawCode: string;
  /** Ceremony-wide code for the public projector and event websocket. */
  eventCode: string;
}

function readMode(): DrawMode {
  return import.meta.env.VITE_DRAW_MODE === 'mock' ? 'mock' : 'api';
}

// There is deliberately no poll interval here any more. Screens are updated by server-pushed events, and the
// only remaining timer is ApiDrawService's safety net for a socket that has been silently black-holed rather
// than closed — a deliberate 20 seconds, not an operator setting, because tuning it down would reintroduce
// the polling this phase removed.
export const appConfig: AppConfig = {
  mode: readMode(),
  apiBaseUrl: (import.meta.env.VITE_API_BASE_URL ?? 'http://localhost:8080').replace(/\/+$/, ''),
  drawCode: import.meta.env.VITE_DRAW_CODE ?? 'RCC-2026-001',
  eventCode: import.meta.env.VITE_EVENT_CODE ?? 'RCC-LEGENDS-2026',
};
