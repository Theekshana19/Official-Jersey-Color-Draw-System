import { useEffect, useMemo, useRef, useState } from 'react';
import { useDrawResource, useDrawService } from '@/app/DrawServiceProvider';
import type { DrawApiError } from '@/services/api/DrawApiError';
import { StaleDataNotice } from '@/components/ui/ConnectionNotice';
import type {
  PublicBatchCard,
  PublicCeremonyLive,
  PublicLivePhase,
  PublicLiveState,
  PublicRevealedEntry,
  PublicRoundLive,
  TeamRevealedPayload,
} from '@/services/contracts/DrawService';
import type { EventStatus } from '@/domain/draw';
import { RevealStage } from '@/features/reveal/RevealStage';
import { BatchBadge } from '@/components/ui/Primitives';

/** How long a freshly revealed jersey holds the projector before it drops back to the wall. */
const SPOTLIGHT_MS = 8000;

const PHASE_LABEL: Record<PublicLivePhase, string> = {
  ABSENT: 'ABSENT',
  AWAITING_LINK: 'AWAITING LINK',
  LINK_ISSUED: 'LINK ISSUED',
  CONNECTED: 'CONNECTED ✓',
  WAITING: 'CONNECTED ✓ / WAITING',
  READY: 'READY / NOT YET SPUN',
  SPINNING: 'SPINNING LIVE NOW',
  REVEALED: '✓ OFFICIAL RESULT',
  OFFLINE: 'OFFLINE',
};

/**
 * The audience screen, laid out for a 1920×1080 projector.
 *
 * Driven by the ceremony-wide public payload so Senior and Junior share one broadcast without an
 * operator switching URLs. Colours appear only for REVEALED batches — never for sealed cards.
 */
export function ProjectorPage() {
  const ceremony = useDrawResource((service) => service.getPublicCeremony());
  const state = ceremony.data;
  const spotlight = useRevealQueue();

  if (!state) {
    return (
      <div className="projector projector--idle">
        <Wordmark />
        <p className="projector__standby">
          {ceremony.failure ? 'Waiting for the draw system' : 'Connecting…'}
        </p>
        {ceremony.failure && (
          <p className="projector__meta">Nothing about the draw has changed. Reconnecting…</p>
        )}
      </div>
    );
  }

  if (spotlight) {
    return (
      <div className="projector projector--reveal">
        <header className="broadcast__header broadcast__header--compact">
          <Wordmark compact />
          <BroadcastTitle />
        </header>
        <RevealStage
          colour={spotlight.colour}
          batchName={spotlight.displayName}
          badgeInitials={spotlight.badgeInitials}
          headline="Officially revealed"
          variant="projector"
        />
        <ProgressStrip ceremony={state} />
      </div>
    );
  }

  if (state.eventStatus === 'COMPLETED') {
    return <FinalWall ceremony={state} stale={ceremony.failure} />;
  }

  if (isPreLive(state.eventStatus)) {
    return (
      <div className="projector projector--idle">
        <Wordmark />
        <BroadcastTitle />
        <p className="projector__standby">
          {state.eventStatus === 'SENIOR_LOCKED' || state.eventStatus === 'JUNIOR_LOCKED'
            ? 'Draw secured'
            : 'Starting soon'}
        </p>
        <p className="projector__meta">
          {state.totalAllocated > 0
            ? `${state.totalRevealed} / ${state.totalAllocated} allocations ready for reveal`
            : 'Waiting for the committee to open the ceremony'}
        </p>
      </div>
    );
  }

  if (state.eventStatus === 'SENIOR_COMPLETED') {
    return <SeniorToJuniorBridge ceremony={state} stale={ceremony.failure} />;
  }

  return <LiveBroadcast ceremony={state} stale={ceremony.failure} />;
}

function isPreLive(status: EventStatus): boolean {
  return status === 'SETUP' || status === 'SENIOR_LOCKED' || status === 'JUNIOR_LOCKED';
}

function LiveBroadcast({
  ceremony,
  stale,
}: {
  ceremony: PublicCeremonyLive;
  stale: DrawApiError | null;
}) {
  const active = activeRound(ceremony);
  const junior = ceremony.rounds.find((round) => round.category === 'JUNIOR');
  const cards = useMemo(() => batchCardsFor(active), [active]);
  const spinning = cards.filter((card) => card.livePhase === 'SPINNING');

  return (
    <div className="projector projector--broadcast">
      <header className="broadcast__header">
        <Wordmark compact />
        <div className="broadcast__headline">
          <BroadcastTitle />
          {active && (
            <p className="broadcast__round">
              {active.label} {active.category}
            </p>
          )}
          <p className="broadcast__progress">
            {progressLabel(ceremony, active)}
          </p>
        </div>
        <LiveBadge />
      </header>

      {spinning.length > 0 && (
        <section className="live-now" aria-label="Live now">
          <p className="live-now__kicker">Live now</p>
          <div className="live-now__row">
            {spinning.map((card) => (
              <div key={card.batchId} className="live-now__card">
                <BatchBadge initials={card.badgeInitials} size="lg" />
                <span className="live-now__name">{card.displayName}</span>
                <span className="live-now__phase">Spinning</span>
              </div>
            ))}
          </div>
          <div className="projector__pulse" aria-hidden />
        </section>
      )}

      <section className="batch-grid" aria-label="Active round batches">
        {cards.map((card) => (
          <BatchPhaseCard key={card.batchId} card={card} />
        ))}
      </section>

      {ceremony.eventStatus === 'SENIOR_LIVE' && junior && (
        <JuniorWaitingStrip round={junior} />
      )}

      <ProgressStrip ceremony={ceremony} />
      <StaleDataNotice failure={stale} />
    </div>
  );
}

function SeniorToJuniorBridge({
  ceremony,
  stale,
}: {
  ceremony: PublicCeremonyLive;
  stale: DrawApiError | null;
}) {
  const senior = ceremony.rounds.find((round) => round.category === 'SENIOR');
  const junior = ceremony.rounds.find((round) => round.category === 'JUNIOR');
  const connected = junior?.live.counts.connected
    ?? junior?.live.batches.filter((batch) => batch.connected).length
    ?? 0;

  return (
    <div className="projector projector--broadcast">
      <header className="broadcast__header">
        <Wordmark compact />
        <div className="broadcast__headline">
          <BroadcastTitle />
          <p className="broadcast__round">Senior draw complete</p>
          <p className="broadcast__progress">Junior round standing by</p>
        </div>
        <LiveBadge />
      </header>

      <section className="bridge">
        <p className="bridge__kicker">Next up</p>
        <p className="bridge__title">Junior jersey colour draw</p>
        <p className="bridge__meta">
          {connected} Junior leader{connected === 1 ? '' : 's'} connected · waiting for ceremony open
        </p>
      </section>

      {senior && (
        <section className="final-wall__block" aria-label="Senior results">
          <p className="final-wall__label">Senior results</p>
          <div className="batch-grid batch-grid--compact">
            {batchCardsFor(senior)
              .filter((card) => card.livePhase === 'REVEALED')
              .map((card) => (
                <BatchPhaseCard key={card.batchId} card={card} compact />
              ))}
          </div>
        </section>
      )}

      <ProgressStrip ceremony={ceremony} />
      <StaleDataNotice failure={stale} />
    </div>
  );
}

function FinalWall({
  ceremony,
  stale,
}: {
  ceremony: PublicCeremonyLive;
  stale: DrawApiError | null;
}) {
  const senior = ceremony.rounds.find((round) => round.category === 'SENIOR');
  const junior = ceremony.rounds.find((round) => round.category === 'JUNIOR');

  return (
    <div className="projector projector--broadcast projector--final">
      <header className="broadcast__header">
        <Wordmark compact />
        <div className="broadcast__headline">
          <BroadcastTitle />
          <p className="broadcast__round">Official draw complete</p>
          <p className="broadcast__progress">
            {ceremony.totalRevealed} / {ceremony.totalAllocated} revealed
          </p>
        </div>
      </header>

      <div className="final-wall">
        {senior && (
          <section className="final-wall__block">
            <p className="final-wall__label">Senior</p>
            <div className="batch-grid batch-grid--compact">
              {batchCardsFor(senior).map((card) => (
                <BatchPhaseCard key={card.batchId} card={card} compact />
              ))}
            </div>
          </section>
        )}
        {junior && (
          <section className="final-wall__block">
            <p className="final-wall__label">Junior</p>
            <div className="batch-grid batch-grid--compact">
              {batchCardsFor(junior).map((card) => (
                <BatchPhaseCard key={card.batchId} card={card} compact />
              ))}
            </div>
          </section>
        )}
      </div>

      <ProgressStrip ceremony={ceremony} />
      <StaleDataNotice failure={stale} />
    </div>
  );
}

function BatchPhaseCard({ card, compact = false }: { card: PublicBatchCard; compact?: boolean }) {
  const revealed = card.livePhase === 'REVEALED' && card.colour;
  const spinning = card.livePhase === 'SPINNING';

  return (
    <article
      className={[
        'phase-card',
        spinning ? 'is-spinning' : '',
        revealed ? 'is-revealed' : '',
        compact ? 'is-compact' : '',
      ]
        .filter(Boolean)
        .join(' ')}
      style={revealed ? { ['--card-colour' as string]: card.colour!.primaryHex } : undefined}
    >
      <header className="phase-card__head">
        <BatchBadge initials={card.badgeInitials} size={compact ? 'sm' : 'md'} />
        <span className="phase-card__name">{card.displayName}</span>
      </header>
      <p className={`phase-card__phase phase-card__phase--${card.livePhase.toLowerCase()}`}>
        {PHASE_LABEL[card.livePhase]}
      </p>
      {revealed && card.colour && (
        <div className="phase-card__result">
          {card.colour.frontImageUrl ? (
            <img
              className="phase-card__jersey"
              src={card.colour.frontImageUrl}
              alt={`${card.colour.name} jersey`}
              loading="eager"
              decoding="async"
            />
          ) : (
            <span
              className="phase-card__swatch phase-card__swatch--lg"
              style={{ background: card.colour.primaryHex }}
              aria-hidden
            />
          )}
          <div className="phase-card__colour">
            <span className="phase-card__slot">
              #{String(card.colour.colourNumber).padStart(2, '0')}
            </span>
            <span className="phase-card__colour-name">{card.colour.name}</span>
          </div>
        </div>
      )}
    </article>
  );
}

function JuniorWaitingStrip({ round }: { round: PublicRoundLive }) {
  const connected =
    round.live.counts.connected
    ?? round.live.batches.filter((batch) => batch.connected).length
    ?? 0;

  return (
    <aside className="junior-strip" aria-label="Junior waiting">
      <span className="junior-strip__label">Waiting for Senior draw</span>
      <span className="junior-strip__meta">{connected} connected</span>
    </aside>
  );
}

function ProgressStrip({ ceremony }: { ceremony: PublicCeremonyLive }) {
  const active = activeRound(ceremony);
  const revealed = active?.live.counts.revealed ?? ceremony.totalRevealed;
  const total =
    active?.live.counts.allocated
    || active?.live.counts.eligibleBatches
    || ceremony.totalAllocated
    || 0;
  const percent = total === 0 ? 0 : Math.round((revealed / total) * 100);

  return (
    <footer className="progress-strip">
      <div className="progress-strip__bar">
        <span className="progress-strip__fill" style={{ width: `${percent}%` }} />
      </div>
      <span className="progress-strip__label">
        {revealed} / {total} revealed
      </span>
    </footer>
  );
}

function BroadcastTitle() {
  return (
    <div className="broadcast__title-block">
      <p className="broadcast__league">RCC Legends Cricket League 2026</p>
      <p className="broadcast__event">Official Jersey Colour Draw</p>
    </div>
  );
}

function LiveBadge() {
  return <span className="broadcast__live">Live</span>;
}

function Wordmark({ compact = false }: { compact?: boolean }) {
  return (
    <div className={`wordmark ${compact ? 'wordmark--compact' : ''}`}>
      <span className="wordmark__rcc">RCC</span>
      <span className="wordmark__legends">LEGENDS</span>
      <span className="wordmark__league">CRICKET LEAGUE 2026</span>
    </div>
  );
}

function activeRound(ceremony: PublicCeremonyLive): PublicRoundLive | undefined {
  if (ceremony.activeCategory) {
    return ceremony.rounds.find((round) => round.category === ceremony.activeCategory);
  }
  return ceremony.rounds.find((round) => round.status === 'LIVE' || round.status === 'LOCKED')
    ?? ceremony.rounds[0];
}

function progressLabel(ceremony: PublicCeremonyLive, active: PublicRoundLive | undefined): string {
  const revealed = active?.live.counts.revealed ?? ceremony.totalRevealed;
  const total =
    active?.live.counts.allocated
    || active?.live.counts.eligibleBatches
    || ceremony.totalAllocated;
  return `${revealed} / ${total} revealed`;
}

/**
 * Prefer enriched `batches` when present; otherwise derive phase cards from the classic
 * revealed / nowDrawing / pending lists so the projector still works before enrichment ships.
 */
function batchCardsFor(round: PublicRoundLive | undefined): PublicBatchCard[] {
  if (!round) return [];
  if (round.live.batches.length > 0) {
    return [...round.live.batches].sort((a, b) => a.displayName.localeCompare(b.displayName));
  }
  return deriveCards(round.live);
}

function deriveCards(live: PublicLiveState): PublicBatchCard[] {
  const cards: PublicBatchCard[] = [
    ...live.revealed.map((entry) => ({
      batchId: entry.batchId,
      displayName: entry.displayName,
      badgeInitials: entry.badgeInitials,
      livePhase: 'REVEALED' as const,
      attendanceStatus: 'READY' as const,
      linkIssued: true,
      connected: false,
      colour: entry.colour,
      revealedAt: entry.revealedAt,
      method: entry.method,
    })),
    ...live.nowDrawing.map((entry) => ({
      batchId: entry.batchId,
      displayName: entry.displayName,
      badgeInitials: entry.badgeInitials,
      livePhase: 'SPINNING' as const,
      attendanceStatus: 'READY' as const,
      linkIssued: true,
      connected: true,
      colour: null,
      revealedAt: null,
      method: null,
    })),
    ...live.pending.map((entry) => ({
      batchId: entry.batchId,
      displayName: entry.displayName,
      badgeInitials: entry.badgeInitials ?? entry.displayName.slice(0, 2),
      livePhase: 'READY' as const,
      attendanceStatus: 'NOT_READY' as const,
      linkIssued: false,
      connected: false,
      colour: null,
      revealedAt: null,
      method: null,
    })),
  ];
  return cards.sort((a, b) => a.displayName.localeCompare(b.displayName));
}

/**
 * The projector's spotlight queue.
 *
 * Several teams finishing within a few hundred milliseconds of each other is normal — twenty leaders spinning
 * at once was always the plan. Playing five full-screen jersey reveals simultaneously is not a presentation,
 * it is a collision, so completed reveals queue and each gets its turn.
 *
 * Two properties matter more than the animation:
 *
 * - **The queue is presentation only.** Every team in it is already REVEALED on the server, already on the
 *   results wall, and already final. Nothing here can change or delay a result.
 * - **It holds nothing historical.** Entries arrive as TEAM_REVEALED events, which are only delivered for
 *   things that happen after this screen connected. A projector opened when eight teams have already revealed
 *   renders those eight from the REST snapshot and queues none of them. Reloading does the same.
 */
function useRevealQueue(): PublicRevealedEntry | null {
  const service = useDrawService();
  const [current, setCurrent] = useState<PublicRevealedEntry | null>(null);
  const queue = useRef<PublicRevealedEntry[]>([]);
  const showing = useRef(false);
  const announced = useRef(new Set<number>());

  useEffect(() => {
    const playNext = () => {
      const next = queue.current.shift();
      if (!next) {
        showing.current = false;
        setCurrent(null);
        return;
      }
      showing.current = true;
      setCurrent(next);
      window.setTimeout(playNext, SPOTLIGHT_MS);
    };

    return service.subscribeToEvents((event) => {
      if (event.eventType !== 'TEAM_REVEALED' || !event.payload) return;

      const payload = event.payload as unknown as TeamRevealedPayload;
      if (!payload.colour) return;

      // A duplicate delivery of the same batch must not queue a second animation. The stream already drops
      // replayed sequence numbers; this guards the case where the same batch is somehow announced twice.
      if (announced.current.has(payload.batchId)) return;
      announced.current.add(payload.batchId);

      queue.current.push({
        batchId: payload.batchId,
        displayName: payload.displayName,
        badgeInitials: payload.badgeInitials,
        colour: payload.colour,
        revealedAt: payload.revealedAt,
        method: payload.method,
      });

      if (!showing.current) {
        playNext();
      }
    });
  }, [service]);

  return current;
}
