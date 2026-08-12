/** @vitest-environment jsdom */
import '@testing-library/jest-dom/vitest';
import { StrictMode } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import type {
  BatchSummary,
  ColourAdminView,
  DrawService,
  FairnessTestResult,
} from '@/services/contracts/DrawService';
import type { JerseyColour } from '@/domain/jerseyColour';

/**
 * COMMITTEE_TEST_ONLY — delete with AdminFairnessTest.tsx.
 *
 * Regression for the StrictMode lifecycle bug: a sticky `cancelled` ref set true during effect
 * cleanup left the page on RANDOMIZING forever. This test renders under StrictMode and asserts the
 * stage machine still reaches COMPLETE with all twenty backend assignments.
 */

const mockService = {
  mode: 'api' as const,
  listBatches: vi.fn(),
  listColours: vi.fn(),
  getEventOverview: vi.fn(),
  runFairnessTest: vi.fn(),
};

vi.mock('@/app/DrawServiceProvider', () => ({
  useDrawService: () => mockService as unknown as DrawService,
}));

vi.mock('@/components/jersey/JerseyGraphic', () => ({
  JerseyGraphic: ({ batchName }: { batchName?: string }) => (
    <div data-testid="jersey-stub">{batchName}</div>
  ),
}));

import { AdminFairnessTest } from './AdminFairnessTest';

function colour(n: number): JerseyColour {
  return {
    id: n,
    colourNumber: n,
    name: `Colour ${n}`,
    primaryHex: `#${String(n).padStart(2, '0')}0000`,
    secondaryHex: '#111111',
    accentHex: '#ffffff',
    frontImageUrl: null,
    backImageUrl: null,
  };
}

function batches(): BatchSummary[] {
  return Array.from({ length: 20 }, (_, index) => {
    const year = 1995 + index;
    return {
      id: index + 1,
      batchYear: year,
      displayName: `${year} A/L`,
      badgeInitials: String(year % 100),
      participationStatus: 'ELIGIBLE',
      attendanceStatus: 'NOT_READY',
      teamLeaderName: null,
      active: true,
      revealState: 'UNREVEALED',
      // One category so the UI count matches the mocked 20-assignment result.
      drawCategory: 'SENIOR',
    };
  });
}

function eventOverview() {
  return {
    eventCode: 'RCC-LEGENDS-2026',
    eventName: 'RCC Legends Cricket League 2026',
    eventStatus: 'SETUP' as const,
    activeColours: 20,
    uncategorisedEligibleBatches: 0,
    rounds: [
      {
        category: 'SENIOR' as const,
        drawCode: 'RCC-2026-002-S',
        roundOrder: 1,
        status: 'DRAFT' as const,
        counts: {
          eligible: 20,
          ready: 0,
          notReady: 20,
          absent: 0,
          allocated: 0,
          revealed: 0,
          pending: 0,
        },
        activeColours: 20,
        commitmentHash: null,
        commitmentDisplay: null,
        algorithmVersion: null,
        lockedAt: null,
        startedAt: null,
        completedAt: null,
        canLock: true,
        canOpen: false,
        canComplete: false,
        membershipFrozen: false,
        waitingFor: null,
      },
    ],
    canLockSenior: true,
    canOpenSenior: false,
    canLockJunior: false,
    canOpenJunior: false,
    canStartNew: false,
  };
}

function colours(): ColourAdminView[] {
  return Array.from({ length: 20 }, (_, index) => ({
    ...colour(index + 1),
    active: true,
    displayOrder: index + 1,
  }));
}

function fairnessResult(): FairnessTestResult {
  const assignmentList = batches().map((batch, index) => ({
    batchId: batch.id,
    batchYear: batch.batchYear,
    displayName: batch.displayName,
    badgeInitials: batch.badgeInitials,
    badgeUrl: null,
    colour: colour(((index * 3) % 20) + 1),
  }));

  return {
    runId: 'test-run-1',
    ranAt: new Date().toISOString(),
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
    assignments: assignmentList,
    unusedColours: [],
  };
}

function renderUnderStrictMode() {
  return render(
    <StrictMode>
      <MemoryRouter>
        <AdminFairnessTest />
      </MemoryRouter>
    </StrictMode>,
  );
}

beforeEach(() => {
  vi.useFakeTimers({ shouldAdvanceTime: true });
  mockService.listBatches.mockResolvedValue(batches());
  mockService.listColours.mockResolvedValue(colours());
  mockService.getEventOverview.mockResolvedValue(eventOverview());
  mockService.runFairnessTest.mockResolvedValue(fairnessResult());
});

afterEach(() => {
  cleanup();
  vi.clearAllMocks();
  vi.useRealTimers();
});

async function startAndAdvanceToComplete() {
  const start = await waitFor(() => screen.getByRole('button', { name: /start random shuffle test/i }));
  expect(start).toBeEnabled();
  fireEvent.click(start);

  expect(document.querySelector('[data-phase="RANDOMIZING"]')).not.toBeNull();

  await act(async () => {
    await vi.advanceTimersByTimeAsync(900);
  });
  expect(document.querySelector('[data-phase="SHUFFLING"]')).not.toBeNull();

  await act(async () => {
    await vi.advanceTimersByTimeAsync(1200);
  });
  expect(document.querySelector('[data-phase="ASSIGNING"]')).not.toBeNull();

  await act(async () => {
    await vi.advanceTimersByTimeAsync(20 * 70 + 450 + 200);
  });

  await waitFor(() => {
    expect(screen.getByText(/test run complete/i)).toBeInTheDocument();
  });
}

describe('AdminFairnessTest StrictMode lifecycle', () => {
  it('progresses RANDOMIZING → SHUFFLING → ASSIGNING → COMPLETE with all 20 assignments', async () => {
    renderUnderStrictMode();
    await startAndAdvanceToComplete();

    expect(mockService.runFairnessTest).toHaveBeenCalledTimes(1);
    expect(mockService.runFairnessTest).toHaveBeenCalledWith('RCC-2026-002-S');
    expect(screen.getByText(/valid one-to-one random allocation/i)).toBeInTheDocument();
    expect(screen.getByText('RCC_SECURE_SHUFFLE_V1')).toBeInTheDocument();
    expect(screen.getByText('SecureRandom')).toBeInTheDocument();
    expect(screen.getAllByTestId('jersey-stub')).toHaveLength(20);
    expect(screen.getByRole('button', { name: /run again/i })).toBeInTheDocument();
  });

  it('Run again calls the backend a second time for a fresh temporary result', async () => {
    const second = fairnessResult();
    second.runId = 'test-run-2';
    second.assignments = [...second.assignments].reverse();
    mockService.runFairnessTest
      .mockResolvedValueOnce(fairnessResult())
      .mockResolvedValueOnce(second);

    renderUnderStrictMode();
    await startAndAdvanceToComplete();

    fireEvent.click(screen.getByRole('button', { name: /run again/i }));
    expect(document.querySelector('[data-phase="RANDOMIZING"]')).not.toBeNull();

    await act(async () => {
      await vi.advanceTimersByTimeAsync(900 + 1200 + 20 * 70 + 450 + 200);
    });
    await waitFor(() => {
      expect(screen.getByText(/test run complete/i)).toBeInTheDocument();
    });
    expect(mockService.runFairnessTest).toHaveBeenCalledTimes(2);
  });
});
