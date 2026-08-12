import { useId } from 'react';
import type { JerseyColour } from '@/domain/jerseyColour';

/**
 * Jersey artwork for a colour slot.
 *
 * When a slot has real artwork (`frontImageUrl` / `backImageUrl`) that image is used. Until the
 * designer's twenty jerseys arrive, the shirt is drawn from the slot's own primary, secondary and
 * accent values.
 *
 * Drawing it rather than reusing the Draco mockups is deliberate: those mockups carry the
 * designer's own slot numbers, which do not match the placeholder colours, so wiring them in now
 * would bake a wrong mapping into the product. When the official designs land, the artwork URLs get
 * filled in and this falls back to being a placeholder for slots that have none.
 */
export function JerseyGraphic({
  colour,
  face,
  batchName,
  squadNumber = '10',
  className,
}: {
  colour: JerseyColour;
  face: 'front' | 'back';
  batchName?: string;
  squadNumber?: string;
  className?: string;
}) {
  const artwork = face === 'front' ? colour.frontImageUrl : colour.backImageUrl;
  if (artwork) {
    return (
      <img
        className={`jersey jersey--photo ${className ?? ''}`}
        src={artwork}
        alt={
          colour.backImageUrl
            ? `${colour.name} jersey, ${face}`
            : `Official design ${String(colour.colourNumber).padStart(2, "0")}, ${colour.name}: front and back`
        }
      />
    );
  }
  return (
    <DrawnJersey
      colour={colour}
      face={face}
      {...(batchName ? { batchName } : {})}
      squadNumber={squadNumber}
      {...(className ? { className } : {})}
    />
  );
}

function DrawnJersey({
  colour,
  face,
  batchName,
  squadNumber = '10',
  className,
}: {
  colour: JerseyColour;
  face: 'front' | 'back';
  batchName?: string;
  squadNumber?: string;
  className?: string;
}) {
  const rawId = useId();
  const id = rawId.replace(/[^a-zA-Z0-9-]/g, '');
  const patternId = `jersey-pattern-${id}`;
  const shadeId = `jersey-shade-${id}`;

  const body =
    'M 78 26 C 88 36, 112 36, 122 26 L 158 41 L 180 96 L 150 106 ' +
    'L 155 214 C 128 225, 72 225, 45 214 L 50 106 L 20 96 L 42 41 Z';

  return (
    <svg
      className={`jersey ${className ?? ''}`}
      viewBox="0 0 200 240"
      role="img"
      aria-label={`${colour.name} jersey, ${face}`}
    >
      <defs>
        {/* The tribal diamond motif the league's jerseys use down the centre and cuffs. */}
        <pattern id={patternId} width="14" height="14" patternUnits="userSpaceOnUse">
          <rect width="14" height="14" fill={colour.secondaryHex} opacity="0.55" />
          <path d="M7 1 L13 7 L7 13 L1 7 Z" fill={colour.accentHex} opacity="0.16" />
          <path d="M7 4.5 L9.5 7 L7 9.5 L4.5 7 Z" fill={colour.accentHex} opacity="0.26" />
        </pattern>
        <linearGradient id={shadeId} x1="0" y1="0" x2="1" y2="1">
          <stop offset="0%" stopColor="#ffffff" stopOpacity="0.16" />
          <stop offset="45%" stopColor="#ffffff" stopOpacity="0.02" />
          <stop offset="100%" stopColor="#000000" stopOpacity="0.26" />
        </linearGradient>
        <clipPath id={`jersey-clip-${id}`}>
          <path d={body} />
        </clipPath>
      </defs>

      <path d={body} fill={colour.primaryHex} />

      <g clipPath={`url(#jersey-clip-${id})`}>
        {/* Patterned centre column. */}
        <rect x="78" y="26" width="44" height="200" fill={`url(#${patternId})`} />
        {/* Angled flashes in the secondary colour. */}
        <path d="M 50 106 L 68 96 L 60 214 L 45 214 Z" fill={colour.secondaryHex} opacity="0.85" />
        <path d="M 150 106 L 132 96 L 140 214 L 155 214 Z" fill={colour.secondaryHex} opacity="0.85" />
        <path d="M 42 41 L 60 47 L 52 78 L 24 88 Z" fill={colour.secondaryHex} opacity="0.6" />
        <path d="M 158 41 L 140 47 L 148 78 L 176 88 Z" fill={colour.secondaryHex} opacity="0.6" />
        {/* Cuff bands. */}
        <rect x="18" y="88" width="36" height="12" fill={`url(#${patternId})`} />
        <rect x="146" y="88" width="36" height="12" fill={`url(#${patternId})`} />
        <rect x="0" y="0" width="200" height="240" fill={`url(#${shadeId})`} />
      </g>

      {/* Collar. */}
      <path
        d="M 78 26 C 88 36, 112 36, 122 26"
        fill="none"
        stroke={colour.secondaryHex}
        strokeWidth="7"
        strokeLinecap="round"
      />
      <path
        d="M 78 26 C 88 36, 112 36, 122 26"
        fill="none"
        stroke={colour.accentHex}
        strokeWidth="1.6"
        strokeLinecap="round"
        opacity="0.7"
      />

      {face === 'front' ? (
        <>
          {/* Polo placket. */}
          <path
            d="M 96 34 L 96 60"
            stroke={colour.accentHex}
            strokeWidth="1.4"
            opacity="0.5"
            fill="none"
          />
          <text
            x="100"
            y="104"
            textAnchor="middle"
            fill={colour.accentHex}
            fontSize="21"
            fontWeight="900"
            letterSpacing="1.5"
          >
            RCC
          </text>
          <text
            x="100"
            y="121"
            textAnchor="middle"
            fill={colour.accentHex}
            fontSize="9"
            fontWeight="700"
            letterSpacing="2.2"
            opacity="0.82"
          >
            LEGENDS
          </text>
          {batchName && (
            <text
              x="100"
              y="196"
              textAnchor="middle"
              fill={colour.accentHex}
              fontSize="8.5"
              fontWeight="700"
              letterSpacing="1.6"
              opacity="0.72"
            >
              {batchName.toUpperCase()}
            </text>
          )}
        </>
      ) : (
        <>
          {batchName && (
            <text
              x="100"
              y="80"
              textAnchor="middle"
              fill={colour.accentHex}
              fontSize="13"
              fontWeight="800"
              letterSpacing="1.6"
            >
              {batchName.toUpperCase()}
            </text>
          )}
          <text
            x="100"
            y="150"
            textAnchor="middle"
            fill={colour.accentHex}
            fontSize="62"
            fontWeight="900"
            letterSpacing="-1"
          >
            {squadNumber}
          </text>
          <text
            x="100"
            y="196"
            textAnchor="middle"
            fill={colour.accentHex}
            fontSize="7.5"
            fontWeight="700"
            letterSpacing="1.4"
            opacity="0.72"
          >
            CRICKET LEAGUE 2026
          </text>
        </>
      )}
    </svg>
  );
}
