import { useState } from 'react';
import { useDrawAction, useDrawResource } from '@/app/DrawServiceProvider';
import type { ColourAdminView, ColourInput } from '@/services/contracts/DrawService';
import { JerseyGraphic } from '@/components/jersey/JerseyGraphic';
import { JerseyArtworkModal } from '@/components/jersey/JerseyArtworkModal';
import { ErrorNote, Panel, StatGrid, StatTile } from '@/components/ui/Primitives';

/**
 * Colour slot management.
 *
 * Everything about a slot is editable data — number, name, the three hex values, the artwork URL, active
 * flag, display order.
 *
 * The twenty rows are now the official Draco designs: slot number = printed design number =
 * /jerseys/jersey-NN.jpeg, all on one row. That is why the reveal, the wheel, the phone and the projector
 * cannot disagree about which jersey a colour is — they all read this record.
 */
export function AdminColours() {
  const colours = useDrawResource((service) => service.listColours());
  const overview = useDrawResource((service) => service.getAdminOverview());
  const { run, error } = useDrawAction();
  const [editing, setEditing] = useState<ColourAdminView | null>(null);
  const [previewing, setPreviewing] = useState<ColourAdminView | null>(null);

  const setupFrozen =
    overview.data != null &&
    overview.data.status !== 'DRAFT' &&
    overview.data.status !== 'READY_FOR_DRAW';

  const rows = colours.data ?? [];
  const active = rows.filter((colour) => colour.active);
  // One sheet per design carries both faces, so having a front is having the official artwork.
  const withArtwork = rows.filter((colour) => colour.frontImageUrl);

  return (
    <div className="page-stack">
      <header className="page-head">
        <div>
          <h1 className="page-title">Jerseys &amp; colours</h1>
          <p className="page-subtitle">
            Twenty official designs. The wheel, the reveal, the phone and the projector are all generated
            from this table, so a design&apos;s number, name and artwork can never disagree.
          </p>
        </div>
      </header>

      <StatGrid>
        <StatTile label="Slots" value={rows.length} />
        <StatTile label="Active" value={active.length} tone="gold" />
        <StatTile label="With real artwork" value={`${withArtwork.length} / ${rows.length}`} />
      </StatGrid>

      <ErrorNote message={error ?? colours.error} />

      {withArtwork.length < rows.length && (
        <Panel tone="warning">
          <p className="panel__note">
            {rows.length - withArtwork.length} designs have no artwork yet, so their jerseys are drawn from
            the slot&apos;s own colours. Set the artwork URL to <code>/jerseys/jersey-NN.jpeg</code> and the
            reveal will show the official sheet instead.
          </p>
        </Panel>
      )}

      {setupFrozen && (
        <Panel tone="warning">
          <p className="panel__note">
            The draw is <strong>{overview.data?.status}</strong>, so colour slots are frozen. The
            allocation was made against exactly these slots.
          </p>
        </Panel>
      )}

      <div className="colour-grid">
        {rows.map((colour) => (
          <article key={colour.id} className={`colour-card ${colour.active ? '' : 'is-inactive'}`}>
            <div className="colour-card__head">
              <span className="colour-card__number">
                {String(colour.colourNumber).padStart(2, '0')}
              </span>
              <span className="colour-card__name">{colour.name}</span>
              {!colour.active && <span className="pill pill--muted">Inactive</span>}
            </div>

            {/*
              The official sheet contains both faces, so it is shown once. Only the drawn placeholder has
              two separate faces worth rendering side by side.
            */}
            <div className="colour-card__preview">
              {colour.frontImageUrl ? (
                <button
                  type="button"
                  className="colour-card__artwork"
                  onClick={() => setPreviewing(colour)}
                  aria-label={`Preview the official ${colour.name} jersey, design ${String(colour.colourNumber).padStart(2, '0')}`}
                >
                  <JerseyGraphic colour={colour} face="front" />
                  <span className="colour-card__zoom">View full design</span>
                </button>
              ) : (
                <>
                  <JerseyGraphic colour={colour} face="front" />
                  <JerseyGraphic colour={colour} face="back" squadNumber="10" />
                </>
              )}
            </div>

            {/*
              Base plus accent, together. Several designs share a base hue — 04 and 16 are both dark green,
              08 and 17 both navy, 09 and 15 both yellow, 13 and 14 both teal — so a single chip would make
              them look like duplicates in the grid. The accent is what tells them apart at a glance.
            */}
            <div className="colour-card__pair" aria-hidden>
              <span
                className="colour-card__pair-base"
                style={{ background: colour.primaryHex, borderColor: colour.secondaryHex }}
              >
                <span className="colour-card__pair-accent" style={{ background: colour.accentHex }} />
              </span>
              <span className="colour-card__pair-label">
                {colour.primaryHex} · {colour.accentHex}
              </span>
            </div>

            <div className="colour-card__swatches">
              <Swatch label="Primary" hex={colour.primaryHex} />
              <Swatch label="Secondary" hex={colour.secondaryHex} />
              <Swatch label="Accent" hex={colour.accentHex} />
            </div>

            {!setupFrozen && (
              <button
                type="button"
                className="button button--ghost button--small"
                onClick={() => setEditing(colour)}
              >
                Edit slot
              </button>
            )}
          </article>
        ))}
      </div>

      {previewing && (
        <JerseyArtworkModal colour={previewing} onClose={() => setPreviewing(null)} />
      )}

      {editing && (
        <ColourEditor
          colour={editing}
          onCancel={() => setEditing(null)}
          onSave={(input) => {
            void run((service) => service.saveColour(input)).then(() => setEditing(null));
          }}
        />
      )}
    </div>
  );
}

function Swatch({ label, hex }: { label: string; hex: string }) {
  return (
    <div className="swatch">
      <span className="swatch__chip" style={{ background: hex }} />
      <span className="swatch__meta">
        <span className="swatch__label">{label}</span>
        <span className="swatch__hex">{hex.toUpperCase()}</span>
      </span>
    </div>
  );
}

function ColourEditor({
  colour,
  onSave,
  onCancel,
}: {
  colour: ColourAdminView;
  onSave: (input: ColourInput) => void;
  onCancel: () => void;
}) {
  const [form, setForm] = useState<ColourInput>({
    id: colour.id,
    colourNumber: colour.colourNumber,
    name: colour.name,
    primaryHex: colour.primaryHex,
    secondaryHex: colour.secondaryHex,
    accentHex: colour.accentHex,
    frontImageUrl: colour.frontImageUrl,
    backImageUrl: colour.backImageUrl,
    active: colour.active,
    displayOrder: colour.displayOrder,
  });

  const set = <K extends keyof ColourInput>(key: K, value: ColourInput[K]) =>
    setForm((current) => ({ ...current, [key]: value }));

  return (
    <div className="modal-backdrop" role="presentation">
      <div className="modal modal--wide" role="dialog" aria-modal="true" aria-label="Edit colour slot">
        <h2 className="modal__title">Edit slot {String(form.colourNumber).padStart(2, '0')}</h2>

        <form
          className="modal__body form-grid"
          onSubmit={(event) => {
            event.preventDefault();
            onSave(form);
          }}
        >
          <label className="field">
            <span className="field__label">Slot number</span>
            <input
              className="input"
              type="number"
              min={1}
              max={99}
              value={form.colourNumber}
              onChange={(event) => set('colourNumber', Number(event.target.value))}
              required
            />
          </label>

          <label className="field">
            <span className="field__label">Display order</span>
            <input
              className="input"
              type="number"
              min={1}
              max={99}
              value={form.displayOrder}
              onChange={(event) => set('displayOrder', Number(event.target.value))}
              required
            />
          </label>

          <label className="field field--wide">
            <span className="field__label">Colour name</span>
            <input
              className="input"
              value={form.name}
              onChange={(event) => set('name', event.target.value)}
              required
            />
          </label>

          {(['primaryHex', 'secondaryHex', 'accentHex'] as const).map((key) => (
            <label className="field" key={key}>
              <span className="field__label">
                {key === 'primaryHex' ? 'Primary' : key === 'secondaryHex' ? 'Secondary' : 'Accent'}
              </span>
              <span className="field__colour">
                <input
                  type="color"
                  className="input input--colour"
                  value={form[key]}
                  onChange={(event) => set(key, event.target.value)}
                />
                <input
                  className="input"
                  value={form[key]}
                  onChange={(event) => set(key, event.target.value)}
                  pattern="#[0-9a-fA-F]{6}"
                  required
                />
              </span>
            </label>
          ))}

          <label className="field field--wide">
            <span className="field__label">Jersey front image URL</span>
            <input
              className="input"
              value={form.frontImageUrl ?? ''}
              onChange={(event) => set('frontImageUrl', event.target.value || null)}
              placeholder="/media/jersey/07-front.png"
            />
          </label>

          <label className="field field--wide">
            <span className="field__label">Jersey back image URL</span>
            <input
              className="input"
              value={form.backImageUrl ?? ''}
              onChange={(event) => set('backImageUrl', event.target.value || null)}
              placeholder="/media/jersey/07-back.png"
            />
          </label>

          <label className="field field--wide field--check">
            <input
              type="checkbox"
              checked={form.active}
              onChange={(event) => set('active', event.target.checked)}
            />
            <span>Active — included in the draw and shown on the wheel</span>
          </label>

          <div className="modal__actions field--wide">
            <button type="button" className="button button--ghost" onClick={onCancel}>
              Cancel
            </button>
            <button type="submit" className="button button--primary">
              Save slot
            </button>
          </div>
        </form>
      </div>
    </div>
  );
}
