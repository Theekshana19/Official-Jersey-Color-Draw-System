import { useCallback, useMemo, useRef, useState } from 'react';
import { DEVELOPMENT_COLOURS } from '@/domain/jerseyColour';
import { WheelScene } from '@/features/wheel/WheelScene';
import type { SpinRequest } from '@/features/wheel/WheelAssembly';
import {
  alignmentErrorDegrees,
  colourNumberUnderPointer,
} from '@/features/wheel/spinMath';
import { preferredFaceResolution } from '@/features/wheel/faceResolution';
import { verifyFaceAlignment } from '@/features/wheel/verifyFaceAlignment';
import { useFrameRate } from '@/hooks/useFrameRate';
import { Masthead } from '@/components/ui/Primitives';

type Phase = 'ready' | 'spinning' | 'revealed';

interface LandingCheck {
  requestedColourNumber: number;
  landedColourNumber: number;
  alignmentErrorDegrees: number;
  passed: boolean;
}

/**
 * Phase 1A technical proof.
 *
 * The question this page exists to answer is narrow: can a real 3D wheel be driven to land on a
 * colour that was decided elsewhere, exactly, every time, at an acceptable frame rate on a phone?
 *
 * So the "backend result" is a dropdown. Choosing a colour here stands in for
 * `POST /api/draws/{drawId}/reveals` returning an allocation that was fixed at lock time. The
 * wheel's only job is to animate to it. Nothing on this page is randomised, and the ceremony
 * dressing — countdown, jersey reveal, projector — is deliberately absent until this is signed off.
 */
export function WheelPrototype() {
  const colours = DEVELOPMENT_COLOURS;
  const [textureResolution] = useState(() => preferredFaceResolution());
  const frameRate = useFrameRate();

  const [requestedColourNumber, setRequestedColourNumber] = useState(7);
  const [extraTurns, setExtraTurns] = useState(5);
  const [durationSeconds, setDurationSeconds] = useState(7);

  const [phase, setPhase] = useState<Phase>('ready');
  const [landing, setLanding] = useState<LandingCheck | null>(null);
  const [history, setHistory] = useState<LandingCheck[]>([]);
  const [spin, setSpin] = useState<SpinRequest | null>(null);
  const spinCounter = useRef(0);

  const requestedColour = useMemo(
    () => colours.find((colour) => colour.colourNumber === requestedColourNumber) ?? colours[0],
    [colours, requestedColourNumber],
  );

  // Runs once. Confirms the painted face and the landing maths describe the same wheel, which the
  // per-spin PASS check cannot establish on its own — see verifyFaceAlignment.ts.
  const alignment = useMemo(() => verifyFaceAlignment(colours, 1024), [colours]);

  const startSpin = useCallback(() => {
    if (phase === 'spinning') return;
    spinCounter.current += 1;
    setLanding(null);
    setPhase('spinning');
    setSpin({
      id: spinCounter.current,
      targetIndex: requestedColourNumber - 1,
      extraTurns,
      durationSeconds,
    });
  }, [phase, requestedColourNumber, extraTurns, durationSeconds]);

  const handleSettled = useCallback(
    (finalRotation: number) => {
      const landedColourNumber = colourNumberUnderPointer(finalRotation, colours.length);
      const error = alignmentErrorDegrees(finalRotation, colours.length);
      const check: LandingCheck = {
        requestedColourNumber,
        landedColourNumber,
        alignmentErrorDegrees: error,
        passed: landedColourNumber === requestedColourNumber && error < 0.001,
      };
      setLanding(check);
      setHistory((previous) => [check, ...previous].slice(0, 12));
      setPhase('revealed');
    },
    [colours.length, requestedColourNumber],
  );

  const allPassed = history.length > 0 && history.every((check) => check.passed);

  return (
    <div className="page">
      <Masthead caption="Official Jersey Colour Draw — Wheel Prototype" />

      <main className="stage">
        <div className="stage__canvas">
          <WheelScene
            colours={colours}
            spin={spin}
            textureResolution={textureResolution}
            onSettled={handleSettled}
          />
          <button
            type="button"
            className="spin-button"
            onClick={startSpin}
            disabled={phase === 'spinning'}
            aria-label="Spin the wheel to reveal the allocated jersey colour"
          >
            {phase === 'spinning' ? '…' : 'SPIN'}
          </button>
        </div>

        <p className="stage__hint">
          {phase === 'spinning'
            ? 'Revealing…'
            : phase === 'revealed'
              ? 'Reveal complete — spin again to confirm it repeats'
              : 'Reveal Your Official Jersey Colour'}
        </p>
      </main>

      <section className="panel" aria-label="Prototype controls">
        <h2 className="panel__title">Simulated backend result</h2>
        <p className="panel__note">
          Stands in for the pre-allocated colour the server returns. The wheel animates to this
          value — it never picks one.
        </p>

        <label className="field">
          <span className="field__label">Allocated colour</span>
          <select
            className="field__input"
            value={requestedColourNumber}
            onChange={(event) => setRequestedColourNumber(Number(event.target.value))}
            disabled={phase === 'spinning'}
          >
            {colours.map((colour) => (
              <option key={colour.id} value={colour.colourNumber}>
                {String(colour.colourNumber).padStart(2, '0')} — {colour.name}
              </option>
            ))}
          </select>
        </label>

        <label className="field">
          <span className="field__label">Full revolutions before landing: {extraTurns}</span>
          <input
            className="field__range"
            type="range"
            min={0}
            max={10}
            step={1}
            value={extraTurns}
            onChange={(event) => setExtraTurns(Number(event.target.value))}
            disabled={phase === 'spinning'}
          />
        </label>

        <label className="field">
          <span className="field__label">Spin duration: {durationSeconds.toFixed(1)}s</span>
          <input
            className="field__range"
            type="range"
            min={3}
            max={12}
            step={0.5}
            value={durationSeconds}
            onChange={(event) => setDurationSeconds(Number(event.target.value))}
            disabled={phase === 'spinning'}
          />
        </label>
      </section>

      <section className="panel" aria-label="Landing verification">
        <h2 className="panel__title">Landing verification</h2>

        {landing ? (
          <div className={`verdict ${landing.passed ? 'verdict--pass' : 'verdict--fail'}`}>
            <span className="verdict__badge">{landing.passed ? 'PASS' : 'FAIL'}</span>
            <dl className="verdict__facts">
              <div>
                <dt>Requested</dt>
                <dd>{String(landing.requestedColourNumber).padStart(2, '0')}</dd>
              </div>
              <div>
                <dt>Landed on</dt>
                <dd>{String(landing.landedColourNumber).padStart(2, '0')}</dd>
              </div>
              <div>
                <dt>Off centre</dt>
                <dd>{landing.alignmentErrorDegrees.toExponential(2)}°</dd>
              </div>
            </dl>
          </div>
        ) : (
          <p className="panel__note">
            Spin to check the segment under the pointer against the requested colour.
          </p>
        )}

        {history.length > 0 && (
          <p className="panel__note">
            {history.length} spin{history.length === 1 ? '' : 's'} this session —{' '}
            <strong>{allPassed ? 'all landed exactly' : 'a landing was off'}</strong>
          </p>
        )}

        {landing && (
          <div className="swatch">
            <span
              className="swatch__chip"
              style={{ background: requestedColour?.primaryHex ?? '#000' }}
            />
            <span className="swatch__name">{requestedColour?.name}</span>
          </div>
        )}
      </section>

      <section className="panel" aria-label="Face alignment self-check">
        <h2 className="panel__title">Face alignment self-check</h2>
        <div className={`verdict ${alignment.allMatch ? 'verdict--pass' : 'verdict--fail'}`}>
          <span className="verdict__badge">{alignment.allMatch ? 'PASS' : 'FAIL'}</span>
          <dl className="verdict__facts">
            <div>
              <dt>Segments</dt>
              <dd>
                {alignment.matched}/{alignment.total}
              </dd>
            </div>
            <div>
              <dt>UV mapping</dt>
              <dd>{alignment.uvConventionHolds ? 'OK' : 'BAD'}</dd>
            </div>
            <div>
              <dt>Texture flip</dt>
              <dd>{alignment.flipYHolds ? 'OK' : 'BAD'}</dd>
            </div>
          </dl>
        </div>
        <p className="panel__note">
          Samples the painted colour at the point that lands under the pointer for each segment. A
          face drawn a segment out, mirrored or rotated would fail here while every spin still
          reported a perfect landing.
        </p>
        {!alignment.allMatch && (
          <ul className="mismatches">
            {alignment.segments
              .filter((entry) => !entry.matches)
              .map((entry) => (
                <li key={entry.colourNumber}>
                  {String(entry.colourNumber).padStart(2, '0')} expected {entry.expectedName}, found{' '}
                  {entry.nearestName}
                </li>
              ))}
          </ul>
        )}
      </section>

      <section className="panel" aria-label="Rendering performance">
        <h2 className="panel__title">Performance</h2>
        <dl className="verdict__facts">
          <div>
            <dt>Frame rate</dt>
            <dd>{frameRate.current || '—'} fps</dd>
          </div>
          <div>
            <dt>Lowest seen</dt>
            <dd>{frameRate.lowest || '—'} fps</dd>
          </div>
          <div>
            <dt>Face texture</dt>
            <dd>
              {textureResolution}
              <span aria-hidden>²</span>
            </dd>
          </div>
        </dl>
        <p className="panel__note">
          Open this page on a real mid-range Android over the LAN and spin it a few times. If the
          lowest reading holds above about 30 fps there, the 3D direction is safe to build on.
        </p>
      </section>
    </div>
  );
}
