import { useEffect, useRef } from 'react';
import type { JerseyColour } from '@/domain/jerseyColour';

/**
 * The official design sheet, full size.
 *
 * <h2>The image is the authority</h2>
 *
 * The supplied JPEG is rendered directly from `/jerseys/jersey-NN.jpeg` with no filter, no transform and no
 * background blend, because it *is* the official colour reference — anything applied on top of it would make
 * the screen disagree with the artwork the committee approved. `object-fit: contain` for the same reason: the
 * sheet carries the front, the back, the badges, the name and the number, and cropping any of it would hide
 * part of what a batch is actually receiving.
 *
 * Which file appears is never computed here. The path arrives on the colour record that the draw resolved to,
 * so the number on screen, the name and the image are three fields of one row and cannot drift apart.
 *
 * <h2>Dismissal</h2>
 *
 * Escape, the close button, and a click on the backdrop — matching {@code ConfirmModal}, so the control
 * centre behaves the same way everywhere. Focus moves to the close button on open and the backdrop click is
 * distinguished from a click inside the panel by target, not by stopping propagation, so a drag that ends
 * outside does not dismiss the panel unexpectedly.
 */
export function JerseyArtworkModal({
  colour,
  onClose,
}: {
  colour: JerseyColour;
  onClose: () => void;
}) {
  const closeRef = useRef<HTMLButtonElement>(null);
  const designNumber = String(colour.colourNumber).padStart(2, '0');

  useEffect(() => {
    closeRef.current?.focus();
    const onKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape') onClose();
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [onClose]);

  return (
    <div
      className="artwork-modal__backdrop"
      role="presentation"
      onClick={(event) => {
        if (event.target === event.currentTarget) onClose();
      }}
    >
      <div
        className="artwork-modal"
        role="dialog"
        aria-modal="true"
        aria-labelledby="artwork-modal-title"
      >
        <header className="artwork-modal__head">
          <div>
            <p className="artwork-modal__eyebrow">Official jersey</p>
            <h2 className="artwork-modal__title" id="artwork-modal-title">
              {designNumber} · {colour.name}
            </h2>
          </div>
          <button
            ref={closeRef}
            type="button"
            className="artwork-modal__close"
            onClick={onClose}
            aria-label="Close"
          >
            ✕
          </button>
        </header>

        <div className="artwork-modal__stage">
          {colour.frontImageUrl ? (
            <img
              className="artwork-modal__image"
              src={colour.frontImageUrl}
              alt={`Official design ${designNumber}, ${colour.name}: front and back`}
            />
          ) : (
            <p className="artwork-modal__missing">
              No official artwork is attached to design {designNumber} yet.
            </p>
          )}
        </div>

        <footer className="artwork-modal__foot">
          <dl className="artwork-modal__meta">
            <div>
              <dt>Design</dt>
              <dd>{designNumber}</dd>
            </div>
            <div>
              <dt>Colour</dt>
              <dd>{colour.name}</dd>
            </div>
            <div>
              <dt>Base</dt>
              <dd>
                <span className="artwork-modal__chip" style={{ background: colour.primaryHex }} />
                {colour.primaryHex}
              </dd>
            </div>
            <div>
              <dt>Accent</dt>
              <dd>
                <span className="artwork-modal__chip" style={{ background: colour.accentHex }} />
                {colour.accentHex}
              </dd>
            </div>
          </dl>
          {/* The file, named, so what is on screen can be checked against what is on disk. */}
          <p className="artwork-modal__source">{colour.frontImageUrl}</p>
        </footer>
      </div>
    </div>
  );
}
