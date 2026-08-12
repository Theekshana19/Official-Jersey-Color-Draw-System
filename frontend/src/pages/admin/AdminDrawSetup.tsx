import { useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { useDrawAction, useDrawResource } from '@/app/DrawServiceProvider';
import type { CeremonyRoundView } from '@/services/contracts/DrawService';
import type { DrawCategory } from '@/domain/draw';
import { DRAW_CATEGORY_LABELS, EVENT_STATUS_LABELS, drawIsTerminal } from '@/domain/draw';
import { ConfirmModal } from '@/components/ui/ConfirmModal';
import {
  DrawStatusPill,
  ErrorNote,
  Panel,
  StatGrid,
  StatTile,
} from '@/components/ui/Primitives';
import { CancelRoundModal } from './CancelRoundModal';

export function AdminDrawSetup() {
  const navigate = useNavigate();
  const event = useDrawResource((service) => service.getEventOverview());
  const { run, busy, error } = useDrawAction();
  const [locking, setLocking] = useState<CeremonyRoundView | null>(null);
  const [cancelling, setCancelling] = useState<CeremonyRoundView | null>(null);

  const openCeremonyDesk = (category: DrawCategory, drawCode: string) => {
    void run(async (service) => {
      await service.openCeremony(drawCode);
      return true as const;
    }).then((opened) => {
      if (!opened) return;
      navigate(`/admin/ceremony?category=${category}`);
    });
  };

  if (!event.data) {
    return <ErrorNote message={event.error ?? 'Loading…'} />;
  }

  const overview = event.data;
  const senior = overview.rounds.find((round) => round.category === 'SENIOR');
  const junior = overview.rounds.find((round) => round.category === 'JUNIOR');

  return (
    <div className="page-stack">
      <header className="page-head">
        <div>
          <h1 className="page-title">Official category draws</h1>
          <p className="page-subtitle">
            {overview.eventName} · {EVENT_STATUS_LABELS[overview.eventStatus]}
          </p>
        </div>
      </header>

      <ErrorNote message={error} />

      {overview.uncategorisedEligibleBatches > 0 && (
        <Panel tone="warning">
          <p className="panel__note">
            Assign every eligible batch a Senior or Junior category before locking.
          </p>
          <Link className="button button--ghost" to="/admin/batches">
            Open batches
          </Link>
        </Panel>
      )}

      <div className="round-grid">
        {senior && (
          <CategoryDrawPanel
            round={senior}
            busy={busy}
            onLock={() => setLocking(senior)}
            onOpen={() => openCeremonyDesk('SENIOR', senior.drawCode)}
            onComplete={() => run((service) => service.completeDraw(senior.drawCode))}
            onCancel={() => setCancelling(senior)}
          />
        )}
        {junior && (
          <CategoryDrawPanel
            round={junior}
            busy={busy}
            onLock={() => setLocking(junior)}
            onOpen={() => openCeremonyDesk('JUNIOR', junior.drawCode)}
            onComplete={() => run((service) => service.completeDraw(junior.drawCode))}
            onCancel={() => setCancelling(junior)}
          />
        )}
      </div>

      <Panel title="How the two rounds work">
        <ul className="assurance">
          <li>Senior locks and reveals first.</li>
          <li>
            Junior cannot lock until Senior is <strong>COMPLETED</strong> — enforced by the backend,
            not only by this screen.
          </li>
          <li>
            Junior receives all {overview.activeColours} active colours again. The same colour may
            appear once in Senior and once in Junior.
          </li>
          <li>Each round gets its own commitment hash.</li>
          <li>
            Cancel aborts a round mid-ceremony. After both rounds are completed or cancelled, use{' '}
            <strong>Start New</strong>.
          </li>
        </ul>
      </Panel>

      <ConfirmModal
        open={locking != null}
        title={
          locking
            ? `Lock ${DRAW_CATEGORY_LABELS[locking.category]} draw?`
            : 'Lock category draw?'
        }
        confirmLabel="🔒 Lock & generate"
        busy={busy}
        onCancel={() => setLocking(null)}
        onConfirm={() => {
          if (!locking) return;
          void run(async (service) => {
            await service.lockDraw(`lock-${locking.drawCode}`, locking.drawCode);
          }).then(() => setLocking(null));
        }}
      >
        {locking && (
          <>
            <p>
              This creates the permanent random allocation for every eligible{' '}
              <strong>{DRAW_CATEGORY_LABELS[locking.category]}</strong> batch using the frozen
              DrawAllocationEngine.
            </p>
            <p className="modal__facts">
              {locking.counts.eligible} batches · {locking.activeColours} colours available ·
              attendance does not affect who is included.
            </p>
            <ul className="modal__list">
              <li>allocations cannot be regenerated</li>
              <li>category membership for this round freezes</li>
              <li>the other category is unaffected</li>
            </ul>
          </>
        )}
      </ConfirmModal>

      <CancelRoundModal
        round={cancelling}
        busy={busy}
        onCancel={() => setCancelling(null)}
        onConfirm={(reason) => {
          const round = cancelling;
          if (!round) return;
          void run((service) => service.cancelDraw(round.drawCode, reason)).then(() =>
            setCancelling(null),
          );
        }}
      />
    </div>
  );
}

function CategoryDrawPanel({
  round,
  busy,
  onLock,
  onOpen,
  onComplete,
  onCancel,
}: {
  round: CeremonyRoundView;
  busy: boolean;
  onLock: () => void;
  onOpen: () => void;
  onComplete: () => void;
  onCancel: () => void;
}) {
  const label = DRAW_CATEGORY_LABELS[round.category];
  const locked =
    round.status === 'LOCKED' || round.status === 'LIVE' || round.status === 'COMPLETED';
  const canCancel = !drawIsTerminal(round.status);

  return (
    <Panel title={`${label} · ${round.drawCode}`}>
      <div className="round-card">
        <div className="round-card__meta">
          <DrawStatusPill status={round.status} />
          {round.waitingFor && (
            <span className="round-card__wait">
              Waiting for {DRAW_CATEGORY_LABELS[round.waitingFor]}
            </span>
          )}
        </div>

        <StatGrid>
          <StatTile label="Eligible" value={round.counts.eligible} tone="gold" />
          <StatTile label="Colours" value={round.activeColours} tone="gold" />
          <StatTile label="Ready" value={round.counts.ready} tone="ready" />
          <StatTile label="Not ready" value={round.counts.notReady} tone="waiting" />
          <StatTile label="Absent" value={round.counts.absent} tone="absent" />
          <StatTile
            label="Revealed"
            value={`${round.counts.revealed} / ${round.counts.allocated || '—'}`}
          />
        </StatGrid>

        {!locked ? (
          <>
            <p className="panel__note">
              Locking allocates every eligible {label} batch against all {round.activeColours}{' '}
              colours. Attendance does not change who is included.
            </p>
            <div className="button-row">
              <button
                type="button"
                className="button button--lock"
                disabled={!round.canLock || busy}
                onClick={onLock}
              >
                {busy ? 'Locking…' : `🔒 Lock & start ${label} draw`}
              </button>
              {canCancel && (
                <button
                  type="button"
                  className="button button--danger"
                  disabled={busy}
                  onClick={onCancel}
                >
                  Cancel {label}
                </button>
              )}
            </div>
            {!round.canLock && (
              <p className="panel__note panel__note--warn">
                {round.waitingFor
                  ? `Complete the ${DRAW_CATEGORY_LABELS[round.waitingFor]} draw first.`
                  : 'Resolve validation / category membership before locking.'}
              </p>
            )}
          </>
        ) : (
          <>
            <dl className="kv">
              <div>
                <dt>Commitment</dt>
                <dd className="kv__mono">{round.commitmentDisplay ?? '—'}</dd>
              </div>
              <div>
                <dt>Full hash</dt>
                <dd className="kv__mono kv__break">{round.commitmentHash ?? '—'}</dd>
              </div>
              <div>
                <dt>Algorithm</dt>
                <dd className="kv__mono">{round.algorithmVersion ?? '—'}</dd>
              </div>
            </dl>
            <div className="button-row">
              {round.canOpen && (
                <button
                  type="button"
                  className="button button--primary"
                  disabled={busy}
                  onClick={onOpen}
                >
                  {busy ? 'Opening…' : `Open ${label} ceremony`}
                </button>
              )}
              {round.status === 'LIVE' && (
                <Link
                  className="button button--primary"
                  to={`/admin/ceremony?category=${round.category}`}
                >
                  Go to {label} ceremony console
                </Link>
              )}
              {round.canComplete && (
                <button
                  type="button"
                  className="button button--ghost"
                  disabled={busy}
                  onClick={onComplete}
                >
                  Complete {label}
                </button>
              )}
              {canCancel && (
                <button
                  type="button"
                  className="button button--danger"
                  disabled={busy}
                  onClick={onCancel}
                >
                  Cancel {label}
                </button>
              )}
              <Link className="button button--ghost" to="/admin/live">
                Live control
              </Link>
            </div>
          </>
        )}
      </div>
    </Panel>
  );
}
