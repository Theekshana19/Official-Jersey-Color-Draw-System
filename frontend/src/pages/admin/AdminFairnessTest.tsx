import { useEffect, useMemo, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { useDrawService } from '@/app/DrawServiceProvider';
import { JerseyGraphic } from '@/components/jersey/JerseyGraphic';
import { BatchBadge, ErrorNote, Masthead } from '@/components/ui/Primitives';
import { DRAW_CATEGORY_LABELS, type DrawCategory } from '@/domain/draw';
import type {
  BatchSummary,
  CeremonyRoundView,
  ColourAdminView,
  FairnessTestAssignment,
  FairnessTestResult,
} from '@/services/contracts/DrawService';

/**
 * COMMITTEE_TEST_ONLY — temporary. Remove this file and its route before the event; see
 * backend/draw-app/src/main/java/com/rcc/jerseydraw/committeetest/README.md.
 *
 * Lets the committee watch the production allocation engine shuffle twenty colours, as many times as they
 * want, without touching the official draw.
 *
 * <h2>The one rule this page must never break</h2>
 *
 * It does not shuffle. There is no randomisation in this file — no `Math.random()`, no local pairing, no
 * reordering of the assignments the server sent. `runFairnessTest()` returns the mapping the backend's
 * `DrawAllocationEngine` produced with `SecureRandom`, and everything below only animates the wait and then
 * draws that result.
 *
 * <h2>StrictMode lifecycle</h2>
 *
 * Phase and result updates are gated by a monotonically increasing {@code runId}, not a sticky
 * {@code cancelled} boolean. React StrictMode runs effect cleanup then setup again without remounting
 * refs; a boolean set true in cleanup and never cleared left the page stuck on RANDOMIZING forever.
 * Bumping the run id on unmount only invalidates in-flight work; the next Start creates a fresh id.
 */

export type FairnessPhase = 'IDLE' | 'RANDOMIZING' | 'SHUFFLING' | 'ASSIGNING' | 'COMPLETE';

const PHASE_STEPS: Array<Exclude<FairnessPhase, 'IDLE' | 'COMPLETE'>> = [
  'RANDOMIZING',
  'SHUFFLING',
  'ASSIGNING',
];

const PHASE_LABELS: Record<Exclude<FairnessPhase, 'IDLE' | 'COMPLETE'>, string> = {
  RANDOMIZING: 'Randomizing',
  SHUFFLING: 'Shuffling all 20',
  ASSIGNING: 'Assigning',
};

/** Minimum time on RANDOMIZING before the centre panel advances. */
const RANDOMIZING_MS = 900;
/** Minimum time into the run before ASSIGNING may begin (after backend responds). */
const SHUFFLING_FLOOR_MS = 2000;
/** Pause between revealing each backend-returned pair during ASSIGNING. */
const PAIR_REVEAL_MS = 70;
/** Brief hold after the last pair before the full result grid. */
const ASSIGNING_HOLD_MS = 450;

export function AdminFairnessTest() {
  const service = useDrawService();

  const [phase, setPhase] = useState<FairnessPhase>('IDLE');
  const [result, setResult] = useState<FairnessTestResult | null>(null);
  const [pendingResult, setPendingResult] = useState<FairnessTestResult | null>(null);
  const [revealedCount, setRevealedCount] = useState(0);
  const [error, setError] = useState<string | null>(null);
  const [batches, setBatches] = useState<BatchSummary[]>([]);
  const [colours, setColours] = useState<ColourAdminView[]>([]);
  const [rounds, setRounds] = useState<CeremonyRoundView[]>([]);
  const [category, setCategory] = useState<DrawCategory>('SENIOR');
  const [runCount, setRunCount] = useState(0);

  const timers = useRef<Array<ReturnType<typeof setTimeout>>>([]);
  /** Bumped on unmount and at the start of each run; callbacks ignore stale ids. */
  const runIdRef = useRef(0);

  useEffect(() => {
    let alive = true;
    Promise.all([service.listBatches(), service.listColours(), service.getEventOverview()])
      .then(([loadedBatches, loadedColours, event]) => {
        if (!alive) return;
        setBatches(loadedBatches.filter((batch) => batch.participationStatus === 'ELIGIBLE'));
        setColours(loadedColours.filter((colour) => colour.active));
        setRounds(event.rounds);
        const senior = event.rounds.find((round) => round.category === 'SENIOR');
        if (senior) setCategory('SENIOR');
        else if (event.rounds.some((round) => round.category === 'JUNIOR')) setCategory('JUNIOR');
      })
      .catch((cause: unknown) => {
        if (!alive) return;
        setError(cause instanceof Error ? cause.message : 'Could not load.');
      });
    return () => {
      alive = false;
    };
  }, [service]);

  const selectedRound = useMemo(
    () => rounds.find((round) => round.category === category) ?? null,
    [rounds, category],
  );

  const categoryBatches = useMemo(() => {
    if (!rounds.length) return batches;
    return batches.filter((batch) => batch.drawCategory === category);
  }, [batches, category, rounds.length]);

  useEffect(() => {
    return () => {
      // Invalidate any in-flight run / timers. Do not leave a sticky "cancelled forever" flag.
      runIdRef.current += 1;
      timers.current.forEach(clearTimeout);
      timers.current = [];
    };
  }, []);

  function schedule(runId: number, ms: number, work: () => void) {
    const handle = setTimeout(() => {
      if (runId !== runIdRef.current) return;
      work();
    }, ms);
    timers.current.push(handle);
  }

  function wait(runId: number, ms: number): Promise<void> {
    return new Promise((resolve) => {
      schedule(runId, ms, () => resolve());
    });
  }

  async function run() {
    const runId = ++runIdRef.current;
    timers.current.forEach(clearTimeout);
    timers.current = [];

    setError(null);
    setResult(null);
    setPendingResult(null);
    setRevealedCount(0);
    setPhase('RANDOMIZING');

    schedule(runId, RANDOMIZING_MS, () => setPhase('SHUFFLING'));

    const started = Date.now();
    try {
      const fresh = await service.runFairnessTest(selectedRound?.drawCode);
      if (runId !== runIdRef.current) return;

      const untilAssigning = Math.max(0, SHUFFLING_FLOOR_MS - (Date.now() - started));
      await wait(runId, untilAssigning);
      if (runId !== runIdRef.current) return;

      setPendingResult(fresh);
      setPhase('ASSIGNING');

      for (let index = 1; index <= fresh.assignments.length; index += 1) {
        await wait(runId, PAIR_REVEAL_MS);
        if (runId !== runIdRef.current) return;
        setRevealedCount(index);
      }

      await wait(runId, ASSIGNING_HOLD_MS);
      if (runId !== runIdRef.current) return;

      setResult(fresh);
      setPendingResult(null);
      setRunCount((count) => count + 1);
      setPhase('COMPLETE');
    } catch (cause: unknown) {
      if (runId !== runIdRef.current) return;
      timers.current.forEach(clearTimeout);
      timers.current = [];
      setPendingResult(null);
      setRevealedCount(0);
      setError(cause instanceof Error ? cause.message : 'The fairness test could not be run.');
      setPhase('IDLE');
    }
  }

  const running = phase === 'RANDOMIZING' || phase === 'SHUFFLING' || phase === 'ASSIGNING';

  return (
    <div className="fairness">
      <header className="fairness__head">
        <Masthead caption="Committee fairness verification" />
        <div className="fairness__banner">
          <p className="fairness__banner-title">🧪 Test mode</p>
          <p className="fairness__banner-body">
            Temporary results only. This page does not affect the Official Draw.
          </p>
        </div>
        <Link className="button button--ghost" to="/admin">
          Back to control centre
        </Link>
      </header>

      <ErrorNote message={error} />

      {phase === 'IDLE' && !result && (
        <section className="fairness__intro">
          {rounds.length > 0 && (
            <div className="fairness__categories" role="tablist" aria-label="Draw category">
              {(['SENIOR', 'JUNIOR'] as DrawCategory[]).map((option) => {
                const round = rounds.find((entry) => entry.category === option);
                return (
                  <button
                    key={option}
                    type="button"
                    role="tab"
                    aria-selected={category === option}
                    className={`fairness__category ${category === option ? 'is-active' : ''}`}
                    disabled={!round || running}
                    onClick={() => {
                      setCategory(option);
                      setError(null);
                    }}
                  >
                    {DRAW_CATEGORY_LABELS[option]}
                    {round ? (
                      <span className="fairness__category-meta">{round.drawCode}</span>
                    ) : (
                      <span className="fairness__category-meta">Not set</span>
                    )}
                  </button>
                );
              })}
            </div>
          )}
          <div className="fairness__counts">
            <div className="fairness__count">
              <span className="fairness__count-value">{categoryBatches.length || '—'}</span>
              <span className="fairness__count-label">
                {rounds.length ? `${DRAW_CATEGORY_LABELS[category]} batches` : 'Batches'}
              </span>
            </div>
            <div className="fairness__count">
              <span className="fairness__count-value">{colours.length || '—'}</span>
              <span className="fairness__count-label">Jersey colours</span>
            </div>
          </div>
          <button
            className="button button--test"
            type="button"
            onClick={() => void run()}
            disabled={!categoryBatches.length || (rounds.length > 0 && !selectedRound)}
          >
            Start random shuffle test
          </button>
          <p className="fairness__note">
            Same engine as the official draw, for one category at a time (Senior 1992–2008 or Junior
            2009–2025). Colour pool is full for each round. Nothing is stored.
          </p>
        </section>
      )}

      {running && (
        <ShufflingView
          batches={categoryBatches}
          colours={colours}
          phase={phase}
          pendingResult={pendingResult}
          revealedCount={revealedCount}
        />
      )}

      {phase === 'COMPLETE' && result && (
        <ResultView
          result={result}
          runCount={runCount}
          categoryLabel={rounds.length ? DRAW_CATEGORY_LABELS[category] : null}
          onRunAgain={() => void run()}
        />
      )}
    </div>
  );
}

/**
 * Input columns + centre engine panel. Pairing rows during ASSIGNING come only from the backend
 * response already held in {@code pendingResult} — never from a local shuffle.
 */
function ShufflingView({
  batches,
  colours,
  phase,
  pendingResult,
  revealedCount,
}: {
  batches: BatchSummary[];
  colours: ColourAdminView[];
  phase: FairnessPhase;
  pendingResult: FairnessTestResult | null;
  revealedCount: number;
}) {
  const chipMotion =
    phase === 'RANDOMIZING' ? 'is-gathering' : phase === 'SHUFFLING' ? 'is-shuffling' : 'is-settling';

  return (
    <section className="fairness__shuffle" data-phase={phase}>
      <p className="fairness__engine-note">
        Using the same backend DrawAllocationEngine as the Official Draw
      </p>

      <div className="fairness__columns">
        <div className={`fairness__column fairness__column--batches ${chipMotion}`}>
          <h2 className="fairness__column-title">Batches</h2>
          <ul className="fairness__list">
            {batches.map((batch, index) => (
              <li
                className={`fairness__chip ${chipMotion}`}
                key={batch.id}
                style={{ animationDelay: `${(index % 10) * 45}ms` }}
              >
                <BatchBadge initials={batch.badgeInitials} size="sm" />
                <span>{batch.displayName}</span>
              </li>
            ))}
          </ul>
        </div>

        <div className="fairness__centre" aria-live="polite">
          <ol className="fairness__phase-track">
            {PHASE_STEPS.map((step) => (
              <li
                className={`fairness__phase-step ${phase === step ? 'is-active' : ''} ${
                  phaseOrder(phase) > phaseOrder(step) ? 'is-done' : ''
                }`}
                key={step}
              >
                {PHASE_LABELS[step]}
                {phase === step && step !== 'ASSIGNING' ? '…' : ''}
                {phase === 'ASSIGNING' && step === 'ASSIGNING' ? '…' : ''}
                {phaseOrder(phase) > phaseOrder(step) ? ' ✓' : ''}
              </li>
            ))}
          </ol>

          <div className="fairness__engine-panel">
            <p className="fairness__engine-panel-title">Secure shuffle</p>
            <ul className="fairness__engine-flow">
              <li>20 Batches</li>
              <li aria-hidden>↓</li>
              <li className={phase !== 'RANDOMIZING' ? 'is-lit' : ''}>SecureRandom</li>
              <li aria-hidden>↓</li>
              <li className={phase === 'SHUFFLING' || phase === 'ASSIGNING' ? 'is-lit' : ''}>
                DrawAllocationEngine
              </li>
              <li aria-hidden>↓</li>
              <li className={phase === 'ASSIGNING' ? 'is-lit' : ''}>20 Unique Pairings</li>
            </ul>
          </div>

          {phase === 'ASSIGNING' && pendingResult && (
            <ul className="fairness__pair-feed">
              {pendingResult.assignments.slice(0, revealedCount).map((assignment) => (
                <li className="fairness__pair-row" key={assignment.batchId}>
                  <span>{assignment.displayName}</span>
                  <span className="fairness__pair-arrow" aria-hidden>
                    →
                  </span>
                  <span className="fairness__slot">
                    #{String(assignment.colour.colourNumber).padStart(2, '0')}
                  </span>
                  <span
                    className="fairness__swatch"
                    style={{ background: assignment.colour.primaryHex }}
                  />
                  <span>{assignment.colour.name}</span>
                </li>
              ))}
            </ul>
          )}
        </div>

        <div className={`fairness__column fairness__column--colours ${chipMotion}`}>
          <h2 className="fairness__column-title">Jersey colours</h2>
          <ul className="fairness__list">
            {colours.map((colour, index) => (
              <li
                className={`fairness__chip ${chipMotion}`}
                key={colour.id}
                style={{ animationDelay: `${(index % 10) * 45}ms` }}
              >
                <span className="fairness__slot">
                  #{String(colour.colourNumber).padStart(2, '0')}
                </span>
                <span className="fairness__swatch" style={{ background: colour.primaryHex }} />
                <span>{colour.name}</span>
              </li>
            ))}
          </ul>
        </div>
      </div>
    </section>
  );
}

function phaseOrder(phase: FairnessPhase): number {
  switch (phase) {
    case 'RANDOMIZING':
      return 1;
    case 'SHUFFLING':
      return 2;
    case 'ASSIGNING':
      return 3;
    case 'COMPLETE':
      return 4;
    default:
      return 0;
  }
}

function ResultView({
  result,
  runCount,
  categoryLabel,
  onRunAgain,
}: {
  result: FairnessTestResult;
  runCount: number;
  categoryLabel: string | null;
  onRunAgain: () => void;
}) {
  const { summary } = result;

  return (
    <section className="fairness__result">
      <div className="fairness__summary">
        <p className="fairness__summary-title">
          Test run complete ✓{categoryLabel ? ` · ${categoryLabel}` : ''}
        </p>
        <dl className="fairness__summary-grid">
          <SummaryRow label="Teams" value={`${summary.teams} / ${summary.teams}`} />
          <SummaryRow label="Colours used" value={`${summary.coloursUsed} / ${summary.coloursOffered}`} />
          <SummaryRow
            label="Unique assignments"
            value={`${summary.uniqueAssignments} / ${summary.teams}`}
          />
          <SummaryRow label="Duplicate colours" value={summary.duplicateColours} />
          <SummaryRow label="Unassigned teams" value={summary.unassignedTeams} />
        </dl>
        <p className={`fairness__verdict ${summary.validOneToOne ? 'is-valid' : 'is-invalid'}`}>
          {summary.validOneToOne
            ? 'Valid one-to-one random allocation ✓'
            : '✗ Invalid allocation — report this immediately'}
        </p>

        <dl className="fairness__meta">
          <div className="fairness__meta-row">
            <dt>Algorithm</dt>
            <dd>{result.algorithm}</dd>
          </div>
          <div className="fairness__meta-row">
            <dt>Random source</dt>
            <dd>SecureRandom</dd>
          </div>
          <div className="fairness__meta-row">
            <dt>Engine</dt>
            <dd>DrawAllocationEngine</dd>
          </div>
        </dl>

        <p className="fairness__note">
          This temporary test used the exact same backend allocation engine used by Official LOCK &amp;
          START.
        </p>
        <p className="fairness__note">
          Run {runCount} · {new Date(result.ranAt).toLocaleTimeString()} · not an official result
        </p>
        <button className="button button--test" type="button" onClick={onRunAgain}>
          Run again
        </button>
      </div>

      <ul className="fairness__grid">
        {result.assignments.map((assignment) => (
          <AssignmentCard key={assignment.batchId} assignment={assignment} />
        ))}
      </ul>

      {result.unusedColours.length > 0 && (
        <p className="fairness__note">
          Not allocated in this run: {result.unusedColours.map((colour) => colour.name).join(', ')}
        </p>
      )}
    </section>
  );
}

function AssignmentCard({ assignment }: { assignment: FairnessTestAssignment }) {
  return (
    <li className="fairness__card">
      <div className="fairness__card-team">
        <BatchBadge initials={assignment.badgeInitials} />
        <span className="fairness__card-name">{assignment.displayName}</span>
      </div>
      <span className="fairness__card-link" aria-hidden>
        ↓
      </span>
      <div className="fairness__card-colour">
        <span className="fairness__slot">
          #{String(assignment.colour.colourNumber).padStart(2, '0')}
        </span>
        <span
          className="fairness__swatch fairness__swatch--lg"
          style={{ background: assignment.colour.primaryHex }}
        />
        <span className="fairness__card-colour-name">{assignment.colour.name}</span>
      </div>
      <JerseyGraphic
        colour={assignment.colour}
        face="front"
        batchName={assignment.displayName}
        className="fairness__jersey"
      />
    </li>
  );
}

function SummaryRow({ label, value }: { label: string; value: string | number }) {
  return (
    <div className="fairness__summary-row">
      <dt>{label}</dt>
      <dd>{value}</dd>
    </div>
  );
}
