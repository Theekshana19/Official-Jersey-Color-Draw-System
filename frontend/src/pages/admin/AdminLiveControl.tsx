import { useMemo, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { useDrawAction, useDrawResource } from '@/app/DrawServiceProvider';
import type {
  AdminOverview,
  BatchSummary,
  CeremonyRoundView,
  DrawCounts,
  EventOverview,
  PublicLivePhase,
} from '@/services/contracts/DrawService';
import type { AttendanceStatus, DrawCategory } from '@/domain/draw';
import {
  ATTENDANCE_LABELS,
  DRAW_CATEGORY_LABELS,
  DRAW_STATUS_LABELS,
  EVENT_STATUS_LABELS,
  drawIsTerminal,
} from '@/domain/draw';
import { ConfirmModal } from '@/components/ui/ConfirmModal';
import {
  AttendancePill,
  BatchBadge,
  DrawStatusPill,
  ErrorNote,
  Panel,
  RevealPill,
  StatGrid,
  StatTile,
} from '@/components/ui/Primitives';
import { CancelRoundModal } from './CancelRoundModal';

const ATTENDANCE_OPTIONS: AttendanceStatus[] = ['READY', 'NOT_READY', 'ABSENT'];

const PHASE_LABEL: Partial<Record<PublicLivePhase, string>> = {
  ABSENT: 'Absent',
  AWAITING_LINK: 'Awaiting link',
  LINK_ISSUED: 'Link issued',
  CONNECTED: 'Connected',
  WAITING: 'Waiting',
  READY: 'Ready to spin',
  SPINNING: 'Spinning',
  REVEALED: 'Revealed',
  OFFLINE: 'Offline',
};

interface LiveBundle {
  event: EventOverview;
  seniorOverview: AdminOverview | null;
  juniorOverview: AdminOverview | null;
}

/**
 * Ceremony control across Senior and Junior rounds. The admin's job here is readiness, the fallback
 * reveal path, and closing each round — never touching an allocation.
 */
export function AdminLiveControl() {
  const navigate = useNavigate();
  const bundle = useDrawResource(async (service): Promise<LiveBundle> => {
    const event = await service.getEventOverview();
    const senior = event.rounds.find((round) => round.category === 'SENIOR');
    const junior = event.rounds.find((round) => round.category === 'JUNIOR');
    const [seniorOverview, juniorOverview] = await Promise.all([
      senior ? service.getAdminOverview(senior.drawCode) : Promise.resolve(null),
      junior ? service.getAdminOverview(junior.drawCode) : Promise.resolve(null),
    ]);
    return { event, seniorOverview, juniorOverview };
  });
  const batches = useDrawResource((service) => service.listBatches());
  const { run, busy, error } = useDrawAction();

  const [revealing, setRevealing] = useState<{ batch: BatchSummary; drawCode: string } | null>(null);
  const [completing, setCompleting] = useState<CeremonyRoundView | null>(null);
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

  if (!bundle.data) {
    return <ErrorNote message={bundle.error ?? 'Loading ceremony…'} />;
  }

  const { event, seniorOverview, juniorOverview } = bundle.data;
  const seniorRound = event.rounds.find((round) => round.category === 'SENIOR');
  const juniorRound = event.rounds.find((round) => round.category === 'JUNIOR');
  const rows = (batches.data ?? []).filter(
    (batch) => batch.active && batch.participationStatus === 'ELIGIBLE',
  );
  const seniorRows = rows.filter((batch) => batch.drawCategory === 'SENIOR');
  const juniorRows = rows.filter((batch) => batch.drawCategory === 'JUNIOR');

  return (
    <div className="page-stack">
      <header className="page-head">
        <div>
          <h1 className="page-title">Live control</h1>
          <p className="page-subtitle">
            {event.eventName} · {EVENT_STATUS_LABELS[event.eventStatus]}
          </p>
        </div>
        <a className="button button--ghost" href="/live" target="_blank" rel="noreferrer">
          Open projector ↗
        </a>
      </header>

      <ErrorNote message={error} />

      <CategoryLivePanel
        category="SENIOR"
        round={seniorRound}
        overview={seniorOverview}
        rows={seniorRows}
        busy={busy}
        onOpen={() => seniorRound && openCeremonyDesk('SENIOR', seniorRound.drawCode)}
        onComplete={() => seniorRound && setCompleting(seniorRound)}
        onCancel={() => seniorRound && setCancelling(seniorRound)}
        onReveal={(batch) =>
          seniorRound && setRevealing({ batch, drawCode: seniorRound.drawCode })
        }
        onSetAttendance={(id, status) =>
          seniorRound &&
          run((service) => service.setAttendance(id, status, seniorRound.drawCode))
        }
      />

      <CategoryLivePanel
        category="JUNIOR"
        round={juniorRound}
        overview={juniorOverview}
        rows={juniorRows}
        busy={busy}
        onOpen={() => juniorRound && openCeremonyDesk('JUNIOR', juniorRound.drawCode)}
        onComplete={() => juniorRound && setCompleting(juniorRound)}
        onCancel={() => juniorRound && setCancelling(juniorRound)}
        onReveal={(batch) =>
          juniorRound && setRevealing({ batch, drawCode: juniorRound.drawCode })
        }
        onSetAttendance={(id, status) =>
          juniorRound &&
          run((service) => service.setAttendance(id, status, juniorRound.drawCode))
        }
      />

      <ConfirmModal
        open={revealing != null}
        title={`Reveal on behalf of ${revealing?.batch.displayName ?? ''}?`}
        confirmLabel="Reveal on behalf"
        busy={busy}
        onCancel={() => setRevealing(null)}
        onConfirm={() => {
          const target = revealing;
          if (!target) return;
          void run(async (service) => {
            await service.revealOnBehalf(target.batch.id, target.drawCode);
            await service.completeRevealOnBehalf(target.batch.id, target.drawCode);
          }).then(() => setRevealing(null));
        }}
      >
        <p>
          This releases the colour allocated to {revealing?.batch.displayName} when the draw was
          locked, and publishes it to the projector.
        </p>
        <p className="modal__note">
          It does not generate a new colour. Recorded as{' '}
          <strong>
            {revealing?.batch.attendanceStatus === 'READY' ? 'revealed on behalf' : 'auto revealed'}
          </strong>
          .
        </p>
      </ConfirmModal>

      <ConfirmModal
        open={completing != null}
        title={`Complete ${completing ? DRAW_CATEGORY_LABELS[completing.category] : ''} draw?`}
        confirmLabel="Complete draw"
        tone="default"
        busy={busy}
        onCancel={() => setCompleting(null)}
        onConfirm={() => {
          const round = completing;
          if (!round) return;
          void run((service) => service.completeDraw(round.drawCode)).then(() =>
            setCompleting(null),
          );
        }}
      >
        <p>
          Completing closes the {completing ? DRAW_CATEGORY_LABELS[completing.category] : ''} round
          and is final for that category.
        </p>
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

function CategoryLivePanel({
  category,
  round,
  overview,
  rows,
  busy,
  onOpen,
  onComplete,
  onCancel,
  onReveal,
  onSetAttendance,
}: {
  category: DrawCategory;
  round: CeremonyRoundView | undefined;
  overview: AdminOverview | null;
  rows: BatchSummary[];
  busy: boolean;
  onOpen: () => void;
  onComplete: () => void;
  onCancel: () => void;
  onReveal: (batch: BatchSummary) => void;
  onSetAttendance: (batchId: number, status: AttendanceStatus) => void;
}) {
  const counts = useMemo(
    () => mergeCounts(overview?.counts, round?.counts, rows),
    [overview?.counts, round?.counts, rows],
  );
  const status = overview?.status ?? round?.status ?? 'DRAFT';
  const unrevealed = rows.filter((batch) => batch.revealState !== 'REVEALED');
  const allRevealed = counts.allocated > 0 && counts.revealed === counts.allocated;
  const canCancelRound = !drawIsTerminal(status);

  if (!round) {
    return (
      <Panel title={`${DRAW_CATEGORY_LABELS[category]} round`}>
        <p className="panel__note">No {DRAW_CATEGORY_LABELS[category].toLowerCase()} round yet.</p>
      </Panel>
    );
  }

  return (
    <Panel
      title={`${DRAW_CATEGORY_LABELS[category]} · ${round.drawCode}`}
      {...(status === 'LIVE'
        ? { tone: 'warning' as const }
        : status === 'COMPLETED'
          ? { tone: 'sealed' as const }
          : {})}
    >
      <div className="page-head" style={{ marginBottom: '1rem' }}>
        <DrawStatusPill status={status} />
        <span className="page-subtitle">
          {DRAW_STATUS_LABELS[status]}
          {overview?.commitmentDisplay ? (
            <>
              {' '}
              · commitment <span className="kv__mono">{overview.commitmentDisplay}</span>
            </>
          ) : null}
        </span>
      </div>

      <StatGrid>
        <StatTile label="Eligible" value={counts.eligible} />
        <StatTile label="Link issued" value={counts.linkIssued} />
        <StatTile label="Connected" value={counts.connected} tone="ready" />
        <StatTile label="Ready" value={counts.ready} tone="ready" />
        <StatTile label="Waiting" value={counts.waiting} tone="waiting" />
        <StatTile label="Spinning" value={counts.spinning} tone="gold" />
        <StatTile
          label="Revealed"
          value={`${counts.revealed} / ${counts.allocated || counts.eligible}`}
          tone="gold"
        />
        <StatTile
          label="Offline / Absent"
          value={counts.offline + counts.absent}
          tone="absent"
        />
      </StatGrid>

      {status === 'LOCKED' && (
        <div style={{ marginTop: '1rem' }}>
          <p className="panel__note">
            Allocations are secured. Open the ceremony to let ready teams reveal.
          </p>
          <div className="button-row">
            <button
              type="button"
              className="button button--primary"
              onClick={onOpen}
              disabled={busy || !round.canOpen}
            >
              {busy ? 'Opening…' : `Open ${DRAW_CATEGORY_LABELS[category]} ceremony`}
            </button>
            {canCancelRound && (
              <button
                type="button"
                className="button button--danger"
                onClick={onCancel}
                disabled={busy}
              >
                Cancel {DRAW_CATEGORY_LABELS[category]}
              </button>
            )}
          </div>
        </div>
      )}

      {status === 'LIVE' && allRevealed && (
        <div style={{ marginTop: '1rem' }}>
          <p className="panel__note">
            All allocations in this round have been revealed. Completing closes it permanently.
          </p>
          <div className="button-row">
            <button
              type="button"
              className="button button--primary"
              onClick={onComplete}
              disabled={busy || !round.canComplete}
            >
              {busy ? 'Completing…' : `Complete ${DRAW_CATEGORY_LABELS[category]} draw`}
            </button>
            {canCancelRound && (
              <button
                type="button"
                className="button button--danger"
                onClick={onCancel}
                disabled={busy}
              >
                Cancel {DRAW_CATEGORY_LABELS[category]}
              </button>
            )}
          </div>
        </div>
      )}

      {status === 'LIVE' && !allRevealed && (
        <div style={{ marginTop: '1rem' }}>
          {unrevealed.length > 0 && (
            <>
              <p className="panel__note">
                {unrevealed.length} still sealed. Reveal on behalf if a phone or network has failed —
                this releases the colour allocated at lock time, never a new one.
              </p>
              <div className="reveal-queue">
                {unrevealed.map((batch) => (
                  <div key={batch.id} className="reveal-queue__row">
                    <span className="reveal-queue__batch">
                      <BatchBadge initials={batch.badgeInitials} size="sm" />
                      {batch.displayName}
                    </span>
                    <AttendancePill status={batch.attendanceStatus} />
                    <RevealPill state={batch.revealState} />
                    <button
                      type="button"
                      className="button button--ghost button--small"
                      onClick={() => onReveal(batch)}
                      disabled={busy}
                    >
                      Reveal on behalf
                    </button>
                  </div>
                ))}
              </div>
            </>
          )}
          {canCancelRound && (
            <div className="button-row" style={{ marginTop: '0.75rem' }}>
              <button
                type="button"
                className="button button--danger"
                onClick={onCancel}
                disabled={busy}
              >
                Cancel {DRAW_CATEGORY_LABELS[category]}
              </button>
            </div>
          )}
        </div>
      )}

      {(status === 'DRAFT' || status === 'READY_FOR_DRAW') && canCancelRound && (
        <div className="button-row" style={{ marginTop: '1rem' }}>
          <button
            type="button"
            className="button button--danger"
            onClick={onCancel}
            disabled={busy}
          >
            Cancel {DRAW_CATEGORY_LABELS[category]}
          </button>
        </div>
      )}

      {status === 'COMPLETED' && (
        <p className="panel__note" style={{ marginTop: '1rem' }}>
          {DRAW_CATEGORY_LABELS[category]} round complete
          {overview?.completedAt
            ? ` · ${new Date(overview.completedAt).toLocaleString()}`
            : ''}
          .
        </p>
      )}

      {status === 'CANCELLED' && (
        <p className="panel__note panel__note--warn" style={{ marginTop: '1rem' }}>
          {DRAW_CATEGORY_LABELS[category]} round cancelled
          {overview?.cancellationReason ? ` · ${overview.cancellationReason}` : ''}.
        </p>
      )}

      <div className="readiness" style={{ marginTop: '1.25rem' }}>
        {rows.map((batch) => (
          <LiveBatchCard
            key={batch.id}
            batch={batch}
            onSetAttendance={onSetAttendance}
          />
        ))}
      </div>
    </Panel>
  );
}

function LiveBatchCard({
  batch,
  onSetAttendance,
}: {
  batch: BatchSummary;
  onSetAttendance: (batchId: number, status: AttendanceStatus) => void;
}) {
  const phase = batch.livePhase;
  const linkLabel = batch.linkIssued ? 'Link issued' : 'No link';
  const connectionLabel = batch.connected
    ? 'Connected'
    : batch.linkIssued
      ? 'Not connected'
      : '—';

  return (
    <article className={`readiness__card is-${batch.attendanceStatus.toLowerCase()}`}>
      <header className="readiness__head">
        <BatchBadge initials={batch.badgeInitials} size="sm" />
        <div>
          <span className="readiness__name">{batch.displayName}</span>
          <p className="page-subtitle" style={{ margin: 0 }}>
            {batch.drawCategory ? DRAW_CATEGORY_LABELS[batch.drawCategory] : 'Uncategorised'}
          </p>
        </div>
      </header>
      <div className="readiness__pills">
        <AttendancePill status={batch.attendanceStatus} />
        <RevealPill state={batch.revealState} />
        {phase && <span className="pill">{PHASE_LABEL[phase] ?? phase}</span>}
      </div>
      <p className="panel__note" style={{ margin: 0 }}>
        {linkLabel} · {connectionLabel}
        {batch.revealState === 'REVEALED' ? ' · Jersey revealed' : ''}
      </p>
      <div className="readiness__actions">
        {ATTENDANCE_OPTIONS.map((option) => (
          <button
            key={option}
            type="button"
            className={`chip ${batch.attendanceStatus === option ? 'is-active' : ''}`}
            onClick={() => onSetAttendance(batch.id, option)}
            disabled={batch.attendanceStatus === option}
          >
            {ATTENDANCE_LABELS[option]}
          </button>
        ))}
      </div>
    </article>
  );
}

interface MergedCounts {
  eligible: number;
  linkIssued: number;
  connected: number;
  ready: number;
  waiting: number;
  spinning: number;
  revealed: number;
  allocated: number;
  offline: number;
  absent: number;
}

function mergeCounts(
  overview: DrawCounts | undefined,
  round: CeremonyRoundView['counts'] | undefined,
  rows: BatchSummary[],
): MergedCounts {
  const fromRows = {
    linkIssued: rows.filter((batch) => batch.linkIssued).length,
    connected: rows.filter((batch) => batch.connected).length,
    waiting: rows.filter((batch) => batch.livePhase === 'WAITING').length,
    spinning: rows.filter(
      (batch) => batch.livePhase === 'SPINNING' || batch.revealState === 'REVEALING',
    ).length,
    offline: rows.filter((batch) => batch.livePhase === 'OFFLINE').length,
  };

  return {
    eligible: overview?.eligibleBatches ?? round?.eligible ?? rows.length,
    linkIssued: overview?.linkIssued ?? fromRows.linkIssued,
    connected: overview?.connected ?? fromRows.connected,
    ready:
      overview?.ready
      ?? round?.ready
      ?? rows.filter((batch) => batch.attendanceStatus === 'READY').length,
    waiting: overview?.waiting ?? fromRows.waiting,
    spinning: overview?.spinning ?? fromRows.spinning,
    revealed:
      overview?.revealed
      ?? round?.revealed
      ?? rows.filter((batch) => batch.revealState === 'REVEALED').length,
    allocated: overview?.allocated ?? round?.allocated ?? 0,
    offline: overview?.offline ?? fromRows.offline,
    absent:
      overview?.absent
      ?? round?.absent
      ?? rows.filter((batch) => batch.attendanceStatus === 'ABSENT').length,
  };
}
