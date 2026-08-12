import { useMemo, useState } from 'react';
import { useDrawAction, useDrawResource } from '@/app/DrawServiceProvider';
import type { AttendanceStatus, DrawCategory, ParticipationStatus } from '@/domain/draw';
import {
  ATTENDANCE_LABELS,
  DRAW_CATEGORY_LABELS,
  PARTICIPATION_LABELS,
} from '@/domain/draw';
import type { BatchSummary } from '@/services/contracts/DrawService';
import { ConfirmModal } from '@/components/ui/ConfirmModal';
import {
  BatchBadge,
  ErrorNote,
  Panel,
  ParticipationPill,
  RevealPill,
  StatGrid,
  StatTile,
} from '@/components/ui/Primitives';

const PARTICIPATION_OPTIONS: ParticipationStatus[] = ['ELIGIBLE', 'WITHDRAWN', 'DISQUALIFIED'];
const ATTENDANCE_OPTIONS: AttendanceStatus[] = ['READY', 'NOT_READY', 'ABSENT'];
const CATEGORY_OPTIONS: DrawCategory[] = ['SENIOR', 'JUNIOR'];

type CategoryFilter = 'ALL' | DrawCategory | 'UNCATEGORISED';

export function AdminBatches() {
  const batches = useDrawResource((service) => service.listBatches());
  const event = useDrawResource((service) => service.getEventOverview());
  const { run, busy, error } = useDrawAction();

  const [newYear, setNewYear] = useState('');
  const [issued, setIssued] = useState<{ batchId: number; url: string } | null>(null);
  const [copied, setCopied] = useState(false);
  const [editing, setEditing] = useState<BatchSummary | null>(null);
  const [editName, setEditName] = useState('');
  const [editLeader, setEditLeader] = useState('');
  const [ensureNote, setEnsureNote] = useState<string | null>(null);
  const [categoryFilter, setCategoryFilter] = useState<CategoryFilter>('ALL');

  const rows = batches.data ?? [];
  const filteredRows = useMemo(() => {
    if (categoryFilter === 'ALL') return rows;
    if (categoryFilter === 'UNCATEGORISED') {
      return rows.filter((batch) => batch.drawCategory == null);
    }
    return rows.filter((batch) => batch.drawCategory === categoryFilter);
  }, [rows, categoryFilter]);

  const eligible = rows.filter(
    (batch) => batch.active && batch.participationStatus === 'ELIGIBLE',
  );
  const seniorFrozen =
    event.data?.rounds.find((round) => round.category === 'SENIOR')?.membershipFrozen ?? false;
  const juniorFrozen =
    event.data?.rounds.find((round) => round.category === 'JUNIOR')?.membershipFrozen ?? false;
  // Setup edits are blocked only while a round is LOCKED or LIVE — COMPLETED/DRAFT stay editable.
  const setupFrozen = event.data?.rounds.some(
    (round) => round.status === 'LOCKED' || round.status === 'LIVE',
  );

  const roundCodeFor = (category: DrawCategory | null) =>
    event.data?.rounds.find((round) => round.category === category)?.drawCode;

  const categoryEditable = (category: DrawCategory | null) => {
    if (category === 'SENIOR') return !seniorFrozen;
    if (category === 'JUNIOR') return !juniorFrozen;
    return !(seniorFrozen && juniorFrozen);
  };

  const openEdit = (batch: BatchSummary) => {
    setEditing(batch);
    setEditName(batch.displayName);
    setEditLeader(batch.teamLeaderName ?? '');
  };

  const saveEdit = async () => {
    if (!editing) return;
    const name = editName.trim();
    if (!name) return;
    await run((s) =>
      s.saveBatch({
        id: editing.id,
        batchYear: editing.batchYear,
        displayName: name,
        teamLeaderName: editLeader.trim() || null,
        participationStatus: editing.participationStatus,
      }),
    );
    setEditing(null);
  };

  const generateLink = async (batchId: number, category: DrawCategory | null) => {
    setIssued(null);
    setCopied(false);
    const drawCode = roundCodeFor(category);
    const link = await run((service) => service.issueTeamAccess(batchId, drawCode));
    if (!link) return;

    const url = `${window.location.origin}${link.drawPath}`;
    setIssued({ batchId, url });
    try {
      await navigator.clipboard.writeText(url);
      setCopied(true);
    } catch {
      // Clipboard access can be refused; the link is on screen to copy by hand.
    }
  };

  const ensureYears = async () => {
    setEnsureNote(null);
    const created = await run((s) => s.ensureBatchYears(1992, 2025, 2008));
    if (created == null) return;

    let note = created === 0
      ? 'All years 1992–2025 were already present.'
      : `Created ${created} missing batch${created === 1 ? '' : 'es'}.`;

    if (!seniorFrozen) {
      const seniorCount = await run((s) => s.setBatchCategoryRange(1992, 2008, 'SENIOR'));
      if (seniorCount != null && seniorCount > 0) {
        note += ` Set ${seniorCount} → Senior.`;
      }
    }
    if (!juniorFrozen) {
      const juniorCount = await run((s) => s.setBatchCategoryRange(2009, 2025, 'JUNIOR'));
      if (juniorCount != null && juniorCount > 0) {
        note += ` Set ${juniorCount} → Junior.`;
      }
    }

    setEnsureNote(note);
  };

  return (
    <div className="page-stack">
      <header className="page-head">
        <div>
          <h1 className="page-title">Batches</h1>
          <p className="page-subtitle">
            Eligibility decides who is in the allocation. Category decides Senior or Junior.
            Readiness only decides who can reveal right now. Inactive batches stay listed but never
            enter the ceremony.
          </p>
        </div>
      </header>

      <StatGrid>
        <StatTile label="Batches" value={rows.length} />
        <StatTile
          label="Active"
          value={rows.filter((batch) => batch.active).length}
          tone="ready"
        />
        <StatTile label="Eligible" value={eligible.length} tone="gold" />
        <StatTile
          label="Senior"
          value={eligible.filter((batch) => batch.drawCategory === 'SENIOR').length}
          tone="gold"
        />
        <StatTile
          label="Junior"
          value={eligible.filter((batch) => batch.drawCategory === 'JUNIOR').length}
          tone="gold"
        />
        <StatTile
          label="Uncategorised"
          value={eligible.filter((batch) => batch.drawCategory == null).length}
          tone="waiting"
        />
      </StatGrid>

      <ErrorNote message={error ?? batches.error ?? event.error} />

      <Panel title="Year coverage">
        <p className="panel__note">
          Creates any missing A/L years from 1992 through 2025 (reactivates inactive ones). Years
          through 2008 default to Senior when the backend assigns categories.
        </p>
        <div className="button-row">
          <button
            type="button"
            className="button button--primary"
            disabled={busy || setupFrozen}
            onClick={() => void ensureYears()}
          >
            Ensure 1992–2025 years
          </button>
        </div>
        {ensureNote && <p className="panel__note">{ensureNote}</p>}
      </Panel>

      <Panel title="Category defaults (convenience only)">
        <p className="panel__note">
          These buttons set a year range. They are not permanent backend rules — each batch stays
          editable until its own category round locks.
        </p>
        <div className="button-row">
          <button
            type="button"
            className="button button--ghost"
            disabled={busy || seniorFrozen}
            onClick={() => run((s) => s.setBatchCategoryRange(1992, 2008, 'SENIOR'))}
          >
            Set 1992–2008 → Senior
          </button>
          <button
            type="button"
            className="button button--ghost"
            disabled={busy || juniorFrozen}
            onClick={() => run((s) => s.setBatchCategoryRange(2009, 2025, 'JUNIOR'))}
          >
            Set 2009–2025 → Junior
          </button>
        </div>
      </Panel>

      {issued && (
        <Panel title="Team access link" tone="warning">
          <p className="panel__note">
            Link for{' '}
            <strong>
              {rows.find((batch) => batch.id === issued.batchId)?.displayName ?? 'this batch'}
            </strong>
            . {copied ? 'Copied to your clipboard.' : 'Copy it now.'} Issued against that batch&apos;s
            category round.
          </p>
          <p className="issued-link">{issued.url}</p>
          <button
            type="button"
            className="button button--ghost button--small"
            onClick={() => setIssued(null)}
          >
            Done — hide link
          </button>
        </Panel>
      )}

      <Panel
        title="Official participants"
        action={
          <label className="batch-filter">
            <span className="batch-filter__label">Category</span>
            <select
              className="select"
              value={categoryFilter}
              aria-label="Filter batches by category"
              onChange={(event) => setCategoryFilter(event.target.value as CategoryFilter)}
            >
              <option value="ALL">All categories</option>
              <option value="SENIOR">Senior</option>
              <option value="JUNIOR">Junior</option>
              <option value="UNCATEGORISED">Uncategorised</option>
            </select>
          </label>
        }
      >
        <div className="table-scroll">
          <table className="table">
            <thead>
              <tr>
                <th scope="col">Batch</th>
                <th scope="col">Status</th>
                <th scope="col">Category</th>
                <th scope="col">Participation</th>
                <th scope="col">Readiness</th>
                <th scope="col">Reveal</th>
                <th scope="col">Team link</th>
                <th scope="col">Actions</th>
              </tr>
            </thead>
            <tbody>
              {filteredRows.length === 0 ? (
                <tr>
                  <td colSpan={8}>
                    <p className="panel__note">No batches match this category filter.</p>
                  </td>
                </tr>
              ) : null}
              {filteredRows.map((batch) => (
                <tr key={batch.id} className={batch.active ? undefined : 'is-inactive'}>
                  <th scope="row" className="table__batch">
                    <BatchBadge initials={batch.badgeInitials} size="sm" />
                    <span>
                      {batch.displayName}
                      {batch.teamLeaderName ? (
                        <span className="table__sub">{batch.teamLeaderName}</span>
                      ) : null}
                    </span>
                  </th>
                  <td>
                    <span className={`pill ${batch.active ? 'pill--active' : 'pill--inactive'}`}>
                      {batch.active ? 'Active' : 'Inactive'}
                    </span>
                  </td>
                  <td>
                    {categoryEditable(batch.drawCategory) && batch.active ? (
                      <select
                        className="select"
                        value={batch.drawCategory ?? ''}
                        onChange={(event) => {
                          const value = event.target.value as DrawCategory;
                          if (!value) return;
                          void run((s) => s.setBatchCategory(batch.id, value));
                        }}
                      >
                        <option value="" disabled>
                          Choose…
                        </option>
                        {CATEGORY_OPTIONS.map((option) => (
                          <option key={option} value={option}>
                            {DRAW_CATEGORY_LABELS[option]}
                          </option>
                        ))}
                      </select>
                    ) : (
                      <span>{batch.drawCategory ? DRAW_CATEGORY_LABELS[batch.drawCategory] : '—'}</span>
                    )}
                  </td>
                  <td>
                    {setupFrozen || !batch.active ? (
                      <ParticipationPill status={batch.participationStatus} />
                    ) : (
                      <select
                        className="select"
                        value={batch.participationStatus}
                        onChange={(event) =>
                          run((s) =>
                            s.setParticipation(
                              batch.id,
                              event.target.value as ParticipationStatus,
                              roundCodeFor(batch.drawCategory),
                            ),
                          )
                        }
                      >
                        {PARTICIPATION_OPTIONS.map((option) => (
                          <option key={option} value={option}>
                            {PARTICIPATION_LABELS[option]}
                          </option>
                        ))}
                      </select>
                    )}
                  </td>
                  <td>
                    {batch.active ? (
                      <select
                        className="select"
                        value={batch.attendanceStatus}
                        onChange={(event) =>
                          run((s) =>
                            s.setAttendance(
                              batch.id,
                              event.target.value as AttendanceStatus,
                              roundCodeFor(batch.drawCategory),
                            ),
                          )
                        }
                      >
                        {ATTENDANCE_OPTIONS.map((option) => (
                          <option key={option} value={option}>
                            {ATTENDANCE_LABELS[option]}
                          </option>
                        ))}
                      </select>
                    ) : (
                      <span>{ATTENDANCE_LABELS[batch.attendanceStatus]}</span>
                    )}
                  </td>
                  <td>
                    <RevealPill state={batch.revealState} />
                  </td>
                  <td>
                    <button
                      type="button"
                      className="button button--ghost button--small"
                      onClick={() => void generateLink(batch.id, batch.drawCategory)}
                      disabled={busy || !batch.drawCategory || !batch.active}
                    >
                      {busy && issued?.batchId === batch.id
                        ? 'Generating…'
                        : issued?.batchId === batch.id
                          ? 'Generate again'
                          : 'Generate access link'}
                    </button>
                  </td>
                  <td>
                    <div className="button-row button-row--compact">
                      <button
                        type="button"
                        className="button button--ghost button--small"
                        disabled={busy || setupFrozen}
                        onClick={() => openEdit(batch)}
                      >
                        Edit
                      </button>
                      {batch.active ? (
                        <button
                          type="button"
                          className="button button--ghost button--small"
                          disabled={busy || setupFrozen}
                          onClick={() => void run((s) => s.deactivateBatch(batch.id))}
                        >
                          Inactive
                        </button>
                      ) : (
                        <button
                          type="button"
                          className="button button--ghost button--small"
                          disabled={busy || setupFrozen}
                          onClick={() => void run((s) => s.reactivateBatch(batch.id))}
                        >
                          Reactivate
                        </button>
                      )}
                    </div>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </Panel>

      {!setupFrozen && (
        <Panel title="Add a batch">
          <form
            className="inline-form"
            onSubmit={(event) => {
              event.preventDefault();
              const year = Number(newYear);
              if (!Number.isInteger(year) || year < 1950 || year > 2100) return;
              void run((s) =>
                s.saveBatch({
                  batchYear: year,
                  displayName: `${year} A/L`,
                  teamLeaderName: null,
                  participationStatus: 'ELIGIBLE',
                }),
              ).then(() => setNewYear(''));
            }}
          >
            <label className="field">
              <span className="field__label">A/L year</span>
              <input
                className="input"
                type="number"
                min={1950}
                max={2100}
                value={newYear}
                onChange={(event) => setNewYear(event.target.value)}
                placeholder="2026"
                required
              />
            </label>
            <button type="submit" className="button button--primary">
              Add batch
            </button>
          </form>
          <p className="panel__note">
            New batches start uncategorised and not ready. Assign Senior or Junior before locking.
          </p>
        </Panel>
      )}

      <ConfirmModal
        open={editing != null}
        title={editing ? `Edit ${editing.batchYear} A/L` : 'Edit batch'}
        confirmLabel="Save"
        cancelLabel="Cancel"
        tone="default"
        busy={busy}
        onCancel={() => setEditing(null)}
        onConfirm={() => void saveEdit()}
      >
        {editing && (
          <>
            <p className="modal__note">
              Year stays {editing.batchYear}. Change display name or team leader only.
            </p>
            <label className="field">
              <span className="field__label">Display name</span>
              <input
                className="input"
                value={editName}
                onChange={(event) => setEditName(event.target.value)}
                required
              />
            </label>
            <label className="field">
              <span className="field__label">Team leader</span>
              <input
                className="input"
                value={editLeader}
                onChange={(event) => setEditLeader(event.target.value)}
                placeholder="Optional"
              />
            </label>
          </>
        )}
      </ConfirmModal>
    </div>
  );
}
