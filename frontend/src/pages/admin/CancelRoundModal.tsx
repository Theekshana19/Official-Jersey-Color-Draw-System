import { useEffect, useState } from 'react';
import { ConfirmModal } from '@/components/ui/ConfirmModal';
import { DRAW_CATEGORY_LABELS } from '@/domain/draw';
import type { CeremonyRoundView } from '@/services/contracts/DrawService';

/**
 * Danger confirm for aborting a Senior/Junior round. Reason is required (backend rejects blank).
 */
export function CancelRoundModal({
  round,
  busy,
  onCancel,
  onConfirm,
}: {
  round: CeremonyRoundView | null;
  busy: boolean;
  onCancel: () => void;
  onConfirm: (reason: string) => void;
}) {
  const [reason, setReason] = useState('');
  const trimmed = reason.trim();
  const label = round ? DRAW_CATEGORY_LABELS[round.category] : '';
  const open = round != null;

  // Clear the reason when the dialog closes or a different round is selected.
  useEffect(() => {
    if (!open) setReason('');
  }, [open, round?.drawCode]);

  return (
    <ConfirmModal
      open={open}
      title={round ? `Cancel ${label} draw?` : 'Cancel draw?'}
      confirmLabel="Cancel this draw"
      cancelLabel="Keep draw"
      busy={busy}
      confirmDisabled={!trimmed}
      focusCancelOnOpen={false}
      onCancel={onCancel}
      onConfirm={() => {
        if (!trimmed || !round) return;
        onConfirm(trimmed);
      }}
    >
      {round && (
        <>
          <p>
            This aborts <strong>{round.drawCode}</strong> ({label}). Allocations and the commitment
            hash stay in the archive — they are not deleted or reshuffled.
          </p>
          <p className="modal__note">
            After Senior and Junior are both completed or cancelled, use <strong>Start New</strong> for
            a fresh DRAFT pair. Eligibility can be edited again once no round is locked or live.
          </p>
          <label className="modal__field">
            <span className="modal__field-label">Reason (required)</span>
            <textarea
              className="modal__textarea"
              rows={3}
              maxLength={500}
              value={reason}
              onChange={(event) => setReason(event.target.value)}
              placeholder="e.g. Wrong roster / technical failure / restart ceremony"
              disabled={busy}
              autoFocus
            />
          </label>
          {!trimmed && <p className="modal__note panel__note--warn">Enter a reason to confirm.</p>}
        </>
      )}
    </ConfirmModal>
  );
}
