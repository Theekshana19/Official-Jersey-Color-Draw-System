/** @vitest-environment jsdom */
import '@testing-library/jest-dom/vitest';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import type { DrawService, TeamState } from '@/services/contracts/DrawService';
import type { JerseyColour } from '@/domain/jerseyColour';
import type { SpinRequest } from '@/features/wheel/WheelAssembly';

/**
 * A returning leader must be shown their reveal, not a record of it.
 *
 * The behaviour under test is the one thing about this page that cannot be checked by looking at it in a
 * hidden browser tab: `requestAnimationFrame` is suspended there, so the wheel never settles and the
 * animation cannot be watched. What matters is verifiable without frames — that opening an
 * already-revealed link starts a spin toward the colour the server already recorded, and that it does so
 * without asking for a new reveal.
 *
 * The wheel is stubbed. Three.js needs WebGL, which jsdom does not have, and the landing mathematics has
 * its own tests in `features/wheel/spinMath.test.ts`. What the stub captures is the `SpinRequest` this page
 * produces, which is the actual contract between the page and the wheel.
 */

const revealForToken = vi.fn();
const completeRevealForToken = vi.fn();
const getTeamState = vi.fn();

const mockService = {
  mode: 'api' as const,
  getTeamState,
  revealForToken,
  completeRevealForToken,
  markReady: vi.fn(),
  identifyTeam: vi.fn(),
  subscribe: () => () => {},
  subscribeToConnection: () => () => {},
};

vi.mock('@/app/DrawServiceProvider', async () => {
  const react = await import('react');
  return {
    useDrawService: () => mockService as unknown as DrawService,
    useLiveConnection: () => 'CONNECTED' as const,
    useDrawAction: () => ({
      run: async (action: (service: DrawService) => Promise<unknown>) =>
        action(mockService as unknown as DrawService),
      busy: false,
      error: null,
      failure: null,
      clearError: () => {},
    }),
    // A minimal stand-in for the real hook: load once, expose the result, never poll.
    useDrawResource: (loader: (service: DrawService) => Promise<unknown>) => {
      const [data, setData] = react.useState<unknown>(null);
      react.useEffect(() => {
        void loader(mockService as unknown as DrawService).then(setData);
        // eslint-disable-next-line react-hooks/exhaustive-deps
      }, []);
      return { data, error: null, failure: null, loading: data === null, reload: () => {} };
    },
  };
});

/** Records what the page asked the wheel to do, instead of rendering WebGL. */
const spins: SpinRequest[] = [];

vi.mock('@/features/wheel/WheelScene', () => ({
  WheelScene: ({ spin }: { spin: SpinRequest | null }) => {
    if (spin && !spins.some((recorded) => recorded.id === spin.id)) {
      spins.push(spin);
    }
    return <div data-testid="wheel-stub" />;
  },
}));

import { TeamDrawPage } from './TeamDrawPage';

function colour(n: number): JerseyColour {
  return {
    id: n,
    colourNumber: n,
    name: `Colour ${n}`,
    primaryHex: '#123456',
    secondaryHex: '#111111',
    accentHex: '#ffffff',
    frontImageUrl: null,
    backImageUrl: null,
  };
}

const WHEEL = Array.from({ length: 20 }, (_, index) => colour(index + 1));

function teamState(overrides: Partial<TeamState> = {}): TeamState {
  return {
    batch: { id: 2, displayName: '1997 A/L', badgeInitials: '97' },
    publicDrawId: 'RCC-2026-001',
    category: 'SENIOR',
    drawStatus: 'LIVE',
    attendanceStatus: 'READY',
    participationStatus: 'ELIGIBLE',
    canReveal: true,
    revealState: 'UNREVEALED',
    colour: null,
    revealedAt: null,
    method: null,
    wheelColours: WHEEL,
    waitingForCategory: null,
    waitingForRevealed: 0,
    waitingForAllocated: 0,
    ...overrides,
  };
}

function renderPage() {
  return render(
    <MemoryRouter initialEntries={['/draw/tok-1997']}>
      <Routes>
        <Route path="/draw/:token" element={<TeamDrawPage />} />
      </Routes>
    </MemoryRouter>,
  );
}

beforeEach(() => {
  spins.length = 0;
  vi.clearAllMocks();
});

afterEach(cleanup);

describe('TeamDrawPage, reopened after the result was released', () => {
  const revealed = () =>
    teamState({
      revealState: 'REVEALED',
      colour: colour(16),
      revealedAt: '2026-08-10T15:59:51.221Z',
      method: 'LIVE_SPIN',
    });

  it('opens the wheel with SPIN, and does not spin by itself', async () => {
    getTeamState.mockResolvedValue(revealed());

    renderPage();

    expect(await screen.findByRole('button', { name: /spin the wheel/i })).toBeInTheDocument();
    // Nothing turns until the leader presses it. A wheel that spins on page load looks like the system
    // revealing at them rather than them performing the reveal.
    expect(spins).toHaveLength(0);
    // And the wording a returning leader must never be met with.
    expect(screen.queryByText(/Already revealed/i)).not.toBeInTheDocument();
  });

  it('spins to the recorded colour when the leader presses SPIN', async () => {
    getTeamState.mockResolvedValue(revealed());

    renderPage();
    fireEvent.click(await screen.findByRole('button', { name: /spin the wheel/i }));

    await waitFor(() => expect(spins).toHaveLength(1));
    // Slot 16 is index 15 on the wheel: the colour the server already recorded, not a new one.
    expect(spins[0]!.targetIndex).toBe(15);
  });

  it('replays without asking for a new reveal, so the official record cannot move', async () => {
    getTeamState.mockResolvedValue(revealed());

    renderPage();
    const spin = await screen.findByRole('button', { name: /spin the wheel/i });
    fireEvent.click(spin);
    await waitFor(() => expect(spins).toHaveLength(1));

    // The whole point: a replay animates a colour already in team state. Calling reveal again would be
    // harmless server-side, but issuing it from here is how a "replay" quietly becomes a second draw.
    expect(revealForToken).not.toHaveBeenCalled();
  });

  it('offers the same spin to a leader who dropped mid-spin, before their result was published', async () => {
    getTeamState.mockResolvedValue(
      teamState({ revealState: 'REVEALING', colour: colour(3), revealedAt: '2026-08-10T15:58:00.000Z' }),
    );

    renderPage();
    fireEvent.click(await screen.findByRole('button', { name: /spin the wheel/i }));

    await waitFor(() => expect(spins).toHaveLength(1));
    expect(spins[0]!.targetIndex).toBe(2);
    expect(revealForToken).not.toHaveBeenCalled();
  });

  it('still gates an unrevealed batch behind Enter draw', async () => {
    getTeamState.mockResolvedValue(teamState());

    renderPage();

    expect(await screen.findByRole('button', { name: /enter draw/i })).toBeInTheDocument();
    expect(spins).toHaveLength(0);
    expect(revealForToken).not.toHaveBeenCalled();
  });
});
