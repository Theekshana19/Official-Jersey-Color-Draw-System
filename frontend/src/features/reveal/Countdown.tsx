import { useEffect, useMemo, useState } from 'react';

/**
 * The beat between the wheel stopping and the jersey appearing.
 *
 * The wheel already knows the answer at this point — the colour number is on screen under the
 * pointer. This exists purely to let the room look at it before the reveal lands, which is what
 * makes a draw feel like a ceremony rather than a form submission.
 */
export function Countdown({
  colourNumber,
  onDone,
  stepMs = 750,
}: {
  colourNumber: number;
  onDone: () => void;
  stepMs?: number;
}) {
  const [step, setStep] = useState(3);

  useEffect(() => {
    if (step === 0) {
      const finish = window.setTimeout(onDone, stepMs * 0.5);
      return () => window.clearTimeout(finish);
    }
    const next = window.setTimeout(() => setStep((current) => current - 1), stepMs);
    return () => window.clearTimeout(next);
  }, [step, stepMs, onDone]);

  const label = useMemo(() => String(colourNumber).padStart(2, '0'), [colourNumber]);

  return (
    <div className="countdown" aria-live="polite">
      <p className="countdown__slot">
        <span className="countdown__slot-label">Colour</span>
        <span className="countdown__slot-number">{label}</span>
      </p>
      <div className={`countdown__digit ${step === 0 ? 'countdown__digit--flash' : ''}`} key={step}>
        {step === 0 ? '' : step}
      </div>
    </div>
  );
}
