import { useState } from 'react';
import { Link } from 'react-router-dom';
import { useDrawAction, useDrawResource } from '@/app/DrawServiceProvider';
import type { CeremonyRoundView, EventOverview } from '@/services/contracts/DrawService';
import { DRAW_CATEGORY_LABELS, DRAW_STATUS_LABELS, EVENT_STATUS_LABELS } from '@/domain/draw';
import { ConfirmModal } from '@/components/ui/ConfirmModal';
import {
  DrawStatusPill,
  ErrorNote,
  Panel,
  StatGrid,
  StatTile,
} from '@/components/ui/Primitives';
import { CancelRoundModal } from './CancelRoundModal';
export function AdminDashboard() {
  const event = useDrawResource((service) => service.getEventOverview());
  const { run, busy, error } = useDrawAction();
  const [confirmStartNew, setConfirmStartNew] = useState(false);
  const [cancelling, setCancelling] = useState<CeremonyRoundView | null>(null);

  if (!event.data) {
    return <ErrorNote message={event.error ?? 'Loading…'} />;
  }

  const overview = event.data;
  const senior = overview.rounds.find((round) => round.category === 'SENIOR');
  const junior = overview.rounds.find((round) => round.category === 'JUNIOR');
  const canStartNew = overview.canStartNew || overview.eventStatus === 'COMPLETED';
  const openRounds = overview.rounds.filter(
    (round) => round.status !== 'COMPLETED' && round.status !== 'CANCELLED',
  );

  return (
    <div className="page-stack">
      <header className="page-head">
        <div>
          <h1 className="page-title">Official Jersey Colour Draw</h1>
          <p className="page-subtitle">
            {overview.eventName} · {overview.eventCode}
          </p>
        </div>
        <div className="page-head__actions">
          <span className="status-pill">{EVENT_STATUS_LABELS[overview.eventStatus]}</span>
          {openRounds.length > 0 && (
            <button
              type="button"
              className="button button--danger"
              disabled={busy}
              onClick={() => setCancelling(openRounds[0] ?? null)}
            >
              {openRounds.length === 1 ? 'Cancel open round' : 'Cancel open rounds'}
            </button>
          )}
          {canStartNew && (
            <button
              type="button"
              className="button button--primary"
              disabled={busy}
              onClick={() => setConfirmStartNew(true)}
            >
              Start New
            </button>
          )}
        </div>
      </header>

      <ErrorNote message={error} />

      {overview.uncategorisedEligibleBatches > 0 && (
        <Panel tone="warning">
          <p className="panel__note">
            {overview.uncategorisedEligibleBatches} eligible batch
            {overview.uncategorisedEligibleBatches === 1 ? '' : 'es'} still need a Senior/Junior
            category before either round can lock.
          </p>
          <Link className="button button--ghost" to="/admin/batches">
            Assign categories
          </Link>
        </Panel>
      )}

      <div className="round-grid">
        {senior && <RoundCard round={senior} overview={overview} />}
        {junior && <RoundCard round={junior} overview={overview} />}
      </div>

      <Panel title="Fairness position">
        <ul className="assurance">
          <li>
            Senior draws first. Junior receives a <strong>fresh full pool of all{' '}
            {overview.activeColours} colours</strong> after Senior completes — the same colour may
            appear once in each category.
          </li>
          <li>
            <strong>Attendance does not affect allocation.</strong> Every eligible batch in a
            category is included when that round locks.
          </li>
          <li>Each category has its own commitment hash and is verified independently.</li>
        </ul>
      </Panel>

      {/*
        COMMITTEE_TEST_ONLY — temporary. Remove this whole block before the event.
      */}
      <section className="test-card">
        <p className="test-card__label">🧪 Committee fairness test</p>
        <p className="test-card__body">
          Test the exact backend random allocation engine before the official ceremony.
        </p>
        <p className="test-card__warning">No result from this test affects the Official Draw.</p>
        <Link className="button button--test" to="/admin/fairness-test">
          Open test mode
        </Link>
      </section>

      <ConfirmModal
        open={confirmStartNew}
        title="Start a new ceremony?"
        confirmLabel="Start new ceremony"
        tone="default"
        busy={busy}
        onCancel={() => setConfirmStartNew(false)}
        onConfirm={() => {
          void run((service) => service.startNewCeremony()).then(() => setConfirmStartNew(false));
        }}
      >
        <p>
          This opens a fresh <strong>DRAFT</strong> Senior and Junior pair for the next ceremony.
        </p>
        <ul className="modal__list">
          <li>previous round results and commitment hashes are kept</li>
          <li>batches and colours carry forward</li>
          <li>you set eligibility and lock when ready</li>
        </ul>
      </ConfirmModal>

      <CancelRoundModal
        round={cancelling}
        busy={busy}
        onCancel={() => setCancelling(null)}
        onConfirm={(reason) => {
          void run(async (service) => {
            for (const round of openRounds) {
              await service.cancelDraw(round.drawCode, reason);
            }
          }).then(() => setCancelling(null));
        }}
      />
    </div>
  );
}

function RoundCard({
  round,
  overview,
}: {
  round: CeremonyRoundView;
  overview: EventOverview;
}) {
  const waiting =
    round.waitingFor != null
      ? `Waiting for ${DRAW_CATEGORY_LABELS[round.waitingFor]} draw`
      : null;
  const canStart =
    round.category === 'SENIOR' ? overview.canLockSenior : overview.canLockJunior;

  return (
    <Panel title={`${DRAW_CATEGORY_LABELS[round.category]} category`}>
      <div className="round-card">
        <div className="round-card__meta">
          <DrawStatusPill status={round.status} />
          <span className="round-card__code">{round.drawCode}</span>
        </div>
        {waiting && <p className="panel__note panel__note--warn">{waiting}</p>}
        <StatGrid>
          <StatTile label="Eligible" value={round.counts.eligible} tone="gold" />
          <StatTile label="Ready" value={round.counts.ready} tone="ready" />
          <StatTile label="Not ready" value={round.counts.notReady} tone="waiting" />
          <StatTile label="Absent" value={round.counts.absent} tone="absent" />
          <StatTile label="Colours" value={round.activeColours} tone="gold" />
          <StatTile
            label="Revealed"
            value={`${round.counts.revealed} / ${round.counts.allocated || round.counts.eligible}`}
          />
        </StatGrid>
        {round.commitmentDisplay && (
          <dl className="kv">
            <div>
              <dt>Commitment</dt>
              <dd className="kv__mono">{round.commitmentDisplay}</dd>
            </div>
          </dl>
        )}
        <div className="button-row">
          <Link className="button button--primary" to="/admin/draw">
            {canStart
              ? `Open ${DRAW_CATEGORY_LABELS[round.category]} draw`
              : `Manage ${DRAW_CATEGORY_LABELS[round.category]}`}
          </Link>
          <Link className="button button--ghost" to="/admin/live">
            Live control
          </Link>
        </div>
        <p className="panel__note">
          Status: {DRAW_STATUS_LABELS[round.status]}
          {round.membershipFrozen ? ' · membership frozen' : ''}
        </p>
      </div>
    </Panel>
  );
}
