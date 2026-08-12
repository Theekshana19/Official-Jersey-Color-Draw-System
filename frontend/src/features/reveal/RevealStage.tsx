import { useMemo } from 'react';
import type { CSSProperties } from 'react';
import type { JerseyColour } from '@/domain/jerseyColour';
import { JerseyGraphic } from '@/components/jersey/JerseyGraphic';
import { BatchBadge } from '@/components/ui/Primitives';

/**
 * The reveal itself, shared by the team phone and the projector so the two never drift apart.
 *
 * The ambient light in this scene is taken from the revealed colour, which is what ties the moment
 * to the result rather than decorating it generically. Motion is restrained on purpose: a slow
 * lift, a widening glow, a drift of particles. It should read as a broadcast presentation, not a
 * prize wheel.
 */
export function RevealStage({
  colour,
  batchName,
  badgeInitials,
  headline,
  variant = 'phone',
  replay,
  footnote,
}: {
  colour: JerseyColour;
  batchName: string;
  badgeInitials: string;
  headline: string;
  variant?: 'phone' | 'projector';
  replay?: { label: string; onReplay: () => void };
  footnote?: string;
}) {
  const particles = useParticles(variant === 'projector' ? 34 : 22);

  const ambient = {
    '--reveal-primary': colour.primaryHex,
    '--reveal-secondary': colour.secondaryHex,
    '--reveal-accent': colour.accentHex,
  } as CSSProperties;

  return (
    <div className={`reveal reveal--${variant}`} style={ambient}>
      <div className="reveal__glow" aria-hidden />
      <div className="reveal__particles" aria-hidden>
        {particles.map((particle, index) => (
          <span key={index} className="reveal__particle" style={particle} />
        ))}
      </div>

      <div className="reveal__content">
        <div className="reveal__identity">
          <BatchBadge initials={badgeInitials} size={variant === 'projector' ? 'lg' : 'md'} />
          <span className="reveal__batch">{batchName}</span>
        </div>

        <p className="reveal__headline">{headline}</p>

        <h1 className="reveal__colour">{colour.name}</h1>
        <p className="reveal__slot">Colour {String(colour.colourNumber).padStart(2, '0')}</p>

        {/*
          One sheet when official artwork exists, two drawn faces when it does not.

          The supplied reference files each contain the front *and* the back on a single sheet, so rendering
          "front" and "back" separately would show the same complete sheet twice. The drawn placeholder does
          have two distinct faces, so that path keeps both.
        */}
        {colour.frontImageUrl ? (
          <figure className="reveal__jerseys reveal__jerseys--sheet">
            <JerseyGraphic colour={colour} face="front" batchName={batchName} />
            <figcaption>Official design {String(colour.colourNumber).padStart(2, '0')}</figcaption>
          </figure>
        ) : (
          <div className="reveal__jerseys">
            <figure className="reveal__jersey">
              <JerseyGraphic colour={colour} face="front" batchName={batchName} />
              <figcaption>Front</figcaption>
            </figure>
            <figure className="reveal__jersey">
              <JerseyGraphic colour={colour} face="back" batchName={batchName} />
              <figcaption>Back</figcaption>
            </figure>
          </div>
        )}

        <p className="reveal__footer">RCC Legends Cricket League 2026</p>
        {footnote && <p className="reveal__footnote">{footnote}</p>}

        {replay && (
          <button type="button" className="button button--ghost reveal__replay" onClick={replay.onReplay}>
            {replay.label}
          </button>
        )}
      </div>
    </div>
  );
}

/** Positions and timings fixed on mount, so the drift does not restart on every render. */
function useParticles(count: number): CSSProperties[] {
  return useMemo(
    () =>
      Array.from({ length: count }, () => ({
        left: `${Math.random() * 100}%`,
        top: `${60 + Math.random() * 45}%`,
        animationDelay: `${Math.random() * 4}s`,
        animationDuration: `${5 + Math.random() * 5}s`,
        opacity: 0.25 + Math.random() * 0.5,
        transform: `scale(${0.5 + Math.random() * 1.1})`,
      })) as CSSProperties[],
    [count],
  );
}
