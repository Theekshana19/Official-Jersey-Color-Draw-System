import { Suspense, lazy, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { useDrawAction, useDrawResource } from '@/app/DrawServiceProvider';
import type { BatchSummary, CeremonyRoundView, EventOverview } from '@/services/contracts/DrawService';
import type { DrawCategory } from '@/domain/draw';
import { DRAW_CATEGORY_LABELS, DRAW_STATUS_LABELS } from '@/domain/draw';
import type { JerseyColour } from '@/domain/jerseyColour';
import type { SpinRequest } from '@/features/wheel/WheelAssembly';
import { preferredFaceResolution } from '@/features/wheel/faceResolution';
import { Countdown } from '@/features/reveal/Countdown';
import { RevealStage } from '@/features/reveal/RevealStage';
import {
  BatchBadge,
  DrawStatusPill,
  ErrorNote,
  Panel,
} from '@/components/ui/Primitives';

const WheelScene = lazy(() =>
  import('@/features/wheel/WheelScene').then((module) => ({ default: module.WheelScene })),
);

type Phase = 'pick' | 'wheel' | 'spinning' | 'countdown' | 'reveal';

function categoryFromSearch(value: string | null): DrawCategory {
  return value === 'JUNIOR' ? 'JUNIOR' : 'SENIOR';
}

/**
 * Meeting-host spin desk.
 *
 * Share `/live` with the audience. Operate this page privately (second screen / phone). Same wheel +
 * jersey reveal as the team link flow — you select the year, press SPIN, then `/live` shows spinning
 * and finally the official jersey after publish.
 */
export function AdminCeremonyConsole() {
  const [searchParams] = useSearchParams();
  const event = useDrawResource((service) => service.getEventOverview());
  const batches = useDrawResource((service) => service.listBatches());
  const colours = useDrawResource((service) => service.listColours());
  const { run, busy, error } = useDrawAction();

  const [category, setCategory] = useState<DrawCategory>(() =>
    categoryFromSearch(searchParams.get('category')),
  );
  const [selectedId, setSelectedId] = useState<number | null>(null);
  const [phase, setPhase] = useState<Phase>('pick');
  const [target, setTarget] = useState<JerseyColour | null>(null);
  const [spin, setSpin] = useState<SpinRequest | null>(null);
  const spinCounter = useRef(0);
  const [textureResolution] = useState(() => preferredFaceResolution());

  useEffect(() => {
    const next = categoryFromSearch(searchParams.get('category'));
    setCategory(next);
    setSelectedId(null);
    setPhase('pick');
    setTarget(null);
    setSpin(null);
  }, [searchParams]);

  const overview = event.data;
  const round = overview?.rounds.find((entry) => entry.category === category);
  const rows = useMemo(() => {
    return (batches.data ?? [])
      .filter((batch) => batch.active && batch.participationStatus === 'ELIGIBLE')
      .filter((batch) => batch.drawCategory === category)
      .sort((a, b) => a.batchYear - b.batchYear);
  }, [batches.data, category]);

  const available = rows.filter(
    (batch) => batch.revealState === 'UNREVEALED' || batch.revealState === 'REVEALING',
  );
  const revealed = rows.filter((batch) => batch.revealState === 'REVEALED');
  const selected = rows.find((batch) => batch.id === selectedId) ?? null;

  const wheelColours = useMemo<JerseyColour[]>(() => {
    return (colours.data ?? [])
      .filter((colour) => colour.active)
      .map((colour) => ({
        id: colour.id,
        colourNumber: colour.colourNumber,
        name: colour.name,
        primaryHex: colour.primaryHex,
        secondaryHex: colour.secondaryHex,
        accentHex: colour.accentHex,
        frontImageUrl: colour.frontImageUrl,
        backImageUrl: colour.backImageUrl,
      }));
  }, [colours.data]);

  const canSpinRound = round?.status === 'LIVE';
  const allDone = rows.length > 0 && available.length === 0;

  const resetToPick = useCallback(() => {
    setPhase('pick');
    setTarget(null);
    setSpin(null);
    setSelectedId(null);
  }, []);

  const startSpin = useCallback(async () => {
    if (!selected || !round || !canSpinRound) return;

    await run(async (service) => {
      const result = await service.revealOnBehalf(selected.id, round.drawCode);
      const index = wheelColours.findIndex((colour) => colour.id === result.colour.id);
      if (index < 0) {
        throw new Error('The allocated colour is not on this wheel.');
      }
      spinCounter.current += 1;
      setTarget(result.colour);
      setSpin({
        id: spinCounter.current,
        targetIndex: index,
        extraTurns: 5,
        durationSeconds: 7,
      });
      setPhase('spinning');
    });
  }, [selected, round, canSpinRound, run, wheelColours]);

  const onWheelSettled = useCallback(() => setPhase('countdown'), []);

  const onCountdownDone = useCallback(async () => {
    setPhase('reveal');
    if (!selected || !round) return;
    await run((service) => service.completeRevealOnBehalf(selected.id, round.drawCode));
  }, [selected, round, run]);

  if (!overview) {
    return <ErrorNote message={event.error ?? 'Loading ceremony…'} />;
  }

  if (phase === 'reveal' && target && selected) {
    return (
      <div className="ceremony">
        <CeremonyChrome overview={overview} round={round} category={category} />
        <RevealStage
          colour={target}
          batchName={selected.displayName}
          badgeInitials={selected.badgeInitials}
          headline="Official jersey"
          variant="projector"
          replay={{
            label: 'Next batch',
            onReplay: resetToPick,
          }}
        />
        <div className="ceremony__after-reveal">
          <button type="button" className="button button--primary" onClick={resetToPick}>
            {allDone && available.length === 0 ? 'Back to round' : 'Next batch'}
          </button>
          <a className="button button--ghost" href="/live" target="_blank" rel="noreferrer">
            Open live screen ↗
          </a>
        </div>
      </div>
    );
  }

  if ((phase === 'wheel' || phase === 'spinning' || phase === 'countdown') && selected) {
    return (
      <div className="ceremony">
        <CeremonyChrome overview={overview} round={round} category={category} />
        <div className="ceremony__stage">
          <div className="ceremony__identity">
            <BatchBadge initials={selected.badgeInitials} size="lg" />
            <h2 className="ceremony__batch">{selected.displayName}</h2>
            <p className="ceremony__hint">
              {phase === 'wheel'
                ? 'Press SPIN — the live screen will show spinning, then the jersey.'
                : phase === 'spinning'
                  ? 'Spinning…'
                  : 'Publishing to live screen…'}
            </p>
          </div>

          <div className="ceremony__wheel">
            <Suspense fallback={<p className="ceremony__note">Preparing the wheel…</p>}>
              <WheelScene
                colours={wheelColours}
                spin={spin}
                textureResolution={textureResolution}
                onSettled={onWheelSettled}
              />
            </Suspense>
            {phase === 'wheel' && (
              <button
                type="button"
                className="spin-button"
                onClick={startSpin}
                disabled={busy}
                aria-label={`Spin for ${selected.displayName}`}
              >
                {busy ? '…' : 'SPIN'}
              </button>
            )}
            {phase === 'countdown' && target && (
              <div className="ceremony__countdown">
                <Countdown colourNumber={target.colourNumber} onDone={onCountdownDone} />
              </div>
            )}
          </div>

          <ErrorNote message={error} />
          <button type="button" className="button button--ghost" onClick={resetToPick} disabled={busy}>
            Cancel selection
          </button>
        </div>
      </div>
    );
  }

  return (
    <div className="ceremony">
      <CeremonyChrome overview={overview} round={round} category={category} />

      <header className="page-head">
        <div>
          <h1 className="page-title">Ceremony console</h1>
          <p className="page-subtitle">
            Share <strong>/live</strong> with the meeting. Use this page only on your private screen —
            select a year, spin, jersey appears on the live board.
          </p>
        </div>
        <a className="button button--ghost" href="/live" target="_blank" rel="noreferrer">
          Open live screen ↗
        </a>
      </header>

      <ErrorNote message={error} />

      <div className="ceremony__tabs" role="tablist" aria-label="Category round">
        {(['SENIOR', 'JUNIOR'] as DrawCategory[]).map((tab) => {
          const tabRound = overview.rounds.find((entry) => entry.category === tab);
          return (
            <button
              key={tab}
              type="button"
              role="tab"
              aria-selected={category === tab}
              className={`ceremony__tab ${category === tab ? 'is-active' : ''}`}
              onClick={() => {
                setCategory(tab);
                resetToPick();
              }}
            >
              <span>{DRAW_CATEGORY_LABELS[tab]}</span>
              {tabRound && (
                <span className="ceremony__tab-meta">
                  {tabRound.counts.revealed}/{tabRound.counts.eligible} · {DRAW_STATUS_LABELS[tabRound.status]}
                </span>
              )}
            </button>
          );
        })}
      </div>

      {!round ? (
        <Panel>
          <p className="panel__note">No {DRAW_CATEGORY_LABELS[category]} round is configured.</p>
        </Panel>
      ) : round.status !== 'LIVE' ? (
        <Panel tone="warning">
          <p className="panel__note">
            {DRAW_CATEGORY_LABELS[category]} is <strong>{DRAW_STATUS_LABELS[round.status]}</strong>.
            Lock and open the ceremony from Official draw / Live control before spinning.
          </p>
          {round.status === 'LOCKED' && (
            <button
              type="button"
              className="button button--primary"
              disabled={busy}
              onClick={() => run((service) => service.openCeremony(round.drawCode))}
            >
              Open {DRAW_CATEGORY_LABELS[category]} ceremony
            </button>
          )}
        </Panel>
      ) : allDone ? (
        <Panel tone="sealed">
          <p className="sealed__headline">
            {DRAW_CATEGORY_LABELS[category]} — all {revealed.length} batches revealed
          </p>
          <p className="panel__note">
            Complete this round when ready, then switch to{' '}
            {category === 'SENIOR' ? 'Junior' : 'the final live wall'}.
          </p>
          {round.canComplete && (
            <button
              type="button"
              className="button button--primary"
              disabled={busy}
              onClick={() => run((service) => service.completeDraw(round.drawCode))}
            >
              Complete {DRAW_CATEGORY_LABELS[category]} draw
            </button>
          )}
        </Panel>
      ) : (
        <>
          <Panel title="Available to spin" tone="default">
            <p className="panel__note">
              Speak the year, then tap it and press SPIN. Already-revealed batches stay on the live
              cards.
            </p>
            <div className="ceremony__years">
              {available.map((batch) => (
                <YearButton
                  key={batch.id}
                  batch={batch}
                  selected={selectedId === batch.id}
                  onSelect={() => {
                    setSelectedId(batch.id);
                    setPhase('wheel');
                    setTarget(null);
                    setSpin(null);
                  }}
                />
              ))}
            </div>
          </Panel>

          {revealed.length > 0 && (
            <Panel title="Already revealed" tone="sealed">
              <div className="ceremony__years ceremony__years--done">
                {revealed.map((batch) => (
                  <span key={batch.id} className="ceremony__year is-done">
                    <BatchBadge initials={batch.badgeInitials} size="sm" />
                    {batch.displayName}
                  </span>
                ))}
              </div>
            </Panel>
          )}
        </>
      )}
    </div>
  );
}

function CeremonyChrome({
  overview,
  round,
  category,
}: {
  overview: EventOverview;
  round: CeremonyRoundView | undefined;
  category: DrawCategory;
}) {
  return (
    <div className="ceremony__chrome">
      <span className="ceremony__chrome-label">
        {overview.eventName} · {DRAW_CATEGORY_LABELS[category]}
      </span>
      {round && <DrawStatusPill status={round.status} />}
      <span className="ceremony__chrome-progress">
        {round
          ? `${round.counts.revealed} / ${round.counts.eligible} revealed`
          : '—'}
      </span>
    </div>
  );
}

function YearButton({
  batch,
  selected,
  onSelect,
}: {
  batch: BatchSummary;
  selected: boolean;
  onSelect: () => void;
}) {
  return (
    <button
      type="button"
      className={`ceremony__year ${selected ? 'is-selected' : ''} ${
        batch.revealState === 'REVEALING' ? 'is-spinning' : ''
      }`}
      onClick={onSelect}
    >
      <BatchBadge initials={batch.badgeInitials} size="sm" />
      <span className="ceremony__year-name">{batch.displayName}</span>
      {batch.revealState === 'REVEALING' && (
        <span className="ceremony__year-tag">Spinning</span>
      )}
    </button>
  );
}
