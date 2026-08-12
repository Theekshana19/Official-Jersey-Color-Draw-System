import { useEffect, useRef } from 'react';
import type { ReactNode } from 'react';

/**
 * Modal for actions that cannot be taken back. Focus moves to the dialog, Escape cancels, and the
 * confirming action is never the default focus — locking an official draw should require a
 * deliberate click, not a stray Enter keypress.
 */
export function ConfirmModal({
  open,
  title,
  children,
  confirmLabel,
  cancelLabel = 'Cancel',
  onConfirm,
  onCancel,
  busy = false,
  confirmDisabled = false,
  tone = 'danger',
  focusCancelOnOpen = true,
}: {
  open: boolean;
  title: string;
  children: ReactNode;
  confirmLabel: string;
  cancelLabel?: string;
  onConfirm: () => void;
  onCancel: () => void;
  busy?: boolean;
  /** Extra guard (e.g. required reason not filled). */
  confirmDisabled?: boolean;
  tone?: 'danger' | 'default';
  /**
   * When true (default), focus the safe dismiss button on open. Set false when the body has its
   * own primary field (e.g. a required reason textarea with autoFocus).
   */
  focusCancelOnOpen?: boolean;
}) {
  const cancelRef = useRef<HTMLButtonElement>(null);
  const onCancelRef = useRef(onCancel);
  const busyRef = useRef(busy);
  onCancelRef.current = onCancel;
  busyRef.current = busy;

  // Focus the safe action only when the dialog opens — not on every parent re-render / keystroke.
  useEffect(() => {
    if (!open || !focusCancelOnOpen) return;
    cancelRef.current?.focus();
  }, [open, focusCancelOnOpen]);

  useEffect(() => {
    if (!open) return;
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape' && !busyRef.current) onCancelRef.current();
    };
    document.addEventListener('keydown', onKeyDown);
    return () => document.removeEventListener('keydown', onKeyDown);
  }, [open]);

  if (!open) return null;

  return (
    <div className="modal-backdrop" role="presentation">
      <div className="modal" role="dialog" aria-modal="true" aria-labelledby="modal-title">
        <h2 className="modal__title" id="modal-title">
          {title}
        </h2>
        <div className="modal__body">{children}</div>
        <div className="modal__actions">
          <button
            type="button"
            className="button button--ghost"
            onClick={onCancel}
            disabled={busy}
            ref={cancelRef}
          >
            {cancelLabel}
          </button>
          <button
            type="button"
            className={`button ${tone === 'danger' ? 'button--danger' : 'button--primary'}`}
            onClick={onConfirm}
            disabled={busy || confirmDisabled}
          >
            {busy ? 'Working…' : confirmLabel}
          </button>
        </div>
      </div>
    </div>
  );
}
