import { Suspense, lazy, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useParams } from 'react-router-dom';
import { useDrawAction, useDrawResource, useDrawService, useLiveConnection } from '@/app/DrawServiceProvider';
import type { LiveConnectionState, TeamState } from '@/services/contracts/DrawService';
import type { JerseyColour } from '@/domain/jerseyColour';
import type { SpinRequest } from '@/features/wheel/WheelAssembly';
import { preferredFaceResolution } from '@/features/wheel/faceResolution';
import { Countdown } from '@/features/reveal/Countdown';
import { RevealStage } from '@/features/reveal/RevealStage';
import { BatchBadge, ErrorNote, Masthead } from '@/components/ui/Primitives';
import { ConnectionNotice } from '@/components/ui/ConnectionNotice';

/**
 * Three.js is a third of the bundle and is not needed until a leader taps "Enter draw". Loading it
 * lazily means the waiting screen — the part someone stares at on venue wifi while nothing is
 * happening — arrives immediately, and the engine downloads behind it.
 */
const WheelScene = lazy(() =>
  import('@/features/wheel/WheelScene').then((module) => ({ default: module.WheelScene })),
);

type Phase = 'gate' | 'wheel' | 'spinning' | 'countdown' | 'reveal';

/**
 * The team leader's phone. Mobile-first, one decision per screen, and built so that losing the
 * network at any point costs the animation and never the result.
 *
 * The colour is fetched from the service the moment SPIN is pressed and the wheel is told to land on
 * it. Nothing here chooses a colour, and there is no code path that could: the only source of a
 * target index is a `JerseyColour` that came back from `reveal()`.
 */
export function TeamDrawPage() {
  const { token = '' } = useParams();
  const service = useDrawService();
  const resource = useDrawResource((service) => service.getTeamState(token));
  const connection = useLiveConnection();

  // Attaches this socket to the batch the token names, so the admin can see which leaders are on the
  // system. Re-sent automatically on every reconnect by the stream.
  useEffect(() => {
    if (token) service.identifyTeam(token);
  }, [service, token]);
  const { run, busy: actionBusy, error: actionError, failure: actionFailure } = useDrawAction();

  const [phase, setPhase] = useState<Phase>('gate');
  const [spin, setSpin] = useState<SpinRequest | null>(null);
  const [target, setTarget] = useState<JerseyColour | null>(null);
  const spinCounter = useRef(0);

  const teamState = resource.data;

  // The wheel face is rasterised from this array, so it must keep a stable identity across the
  // reloads the live subscription triggers — otherwise the texture is rebuilt on every broadcast.
  const coloursSignature = (teamState?.wheelColours ?? [])
    .map((colour) => `${colour.id}:${colour.colourNumber}:${colour.primaryHex}:${colour.name}`)
    .join('|');
  const wheelColours = useMemo<JerseyColour[]>(
    () => teamState?.wheelColours ?? [],
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [coloursSignature],
  );

  const [textureResolution] = useState(() => preferredFaceResolution());

  /**
   * Replays a reveal that already happened. Deliberately animates the colour already on the team's
   * state rather than calling `reveal()` again — the result is permanent, the presentation is not.
   *
   * @returns false when the wheel cannot show it, so the caller can fall back to the plain result.
   */
  const replay = useCallback((): boolean => {
    if (!teamState?.colour) return false;
    const index = wheelColours.findIndex((colour) => colour.id === teamState.colour!.id);
    if (index < 0) return false;
    spinCounter.current += 1;
    setTarget(teamState.colour);
    setSpin({ id: spinCounter.current, targetIndex: index, extraTurns: 4, durationSeconds: 6 });
    setPhase('spinning');
    return true;
  }, [teamState, wheelColours]);

  /**
   * Asks the server for this team's allocation, then tells the wheel where to stop.
   *
   * The only source of a target index is a colour that came back over HTTP. There is no local lookup, no
   * remaining-colours pool and no randomness on this path — if the request fails, nothing spins.
   */
  const startSpin = useCallback(async () => {
    if (!teamState) return;

    // Already released — a phone that dropped mid-spin, or an admin reveal on this batch's behalf. The
    // press animates the colour this batch already owns and asks the server for nothing, so pressing it
    // again can neither produce a second allocation nor move `revealedAt`.
    if (teamState.colour && teamState.revealState !== 'UNREVEALED') {
      replay();
      return;
    }

    await run(async (service) => {
      const result = await service.revealForToken(token);
      const index = wheelColours.findIndex((colour) => colour.id === result.colour.id);
      if (index < 0) {
        throw new Error('The allocated colour is not on this wheel.');
      }
      spinCounter.current += 1;
      setTarget(result.colour);
      setSpin({
        id: spinCounter.current,
        targetIndex: index,
        extraTurns: 5,
        durationSeconds: 7,
      });
      setPhase('spinning');
    });
  }, [teamState, wheelColours, run, token, replay]);

  /**
   * A leader who opens their link after their result was released gets the wheel, not a receipt.
   *
   * They land on the wheel with SPIN under their thumb, exactly as a leader who has not revealed yet — and
   * nothing moves until they press it. Spinning on their behalf would be worse than the status line it
   * replaced: a wheel that turns by itself the moment a page loads looks like a machine doing something to
   * them, when the whole point of the ceremony is that the leader performs the reveal.
   *
   * Two situations reach this. A leader whose phone died mid-spin gets the moment they missed, and the
   * completion at the end of it publishes to the projector, which previously needed the administrator to
   * step in. And a leader opening their link for the first time after an admin revealed on their behalf
   * sees their colour arrive rather than being handed a record of something that happened without them.
   *
   * Whichever it is, pressing SPIN replays; it never re-draws. See {@link startSpin}.
   *
   * Guarded by a ref rather than by state, because the live subscription re-reads team state on every
   * broadcast, and this must decide the opening screen once per visit rather than once per event.
   */
  const openedWheel = useRef(false);
  const [wheelUnavailable, setWheelUnavailable] = useState(false);

  useEffect(() => {
    if (openedWheel.current || phase !== 'gate') return;
    if (!teamState?.colour || teamState.revealState === 'UNREVEALED') return;
    // The wheel face arrives with team state; without it there is nothing to land on yet.
    if (wheelColours.length === 0) return;

    openedWheel.current = true;
    const onWheel = wheelColours.some((colour) => colour.id === teamState.colour!.id);
    if (onWheel) {
      setPhase('wheel');
    } else {
      setWheelUnavailable(true);
    }
  }, [phase, teamState, wheelColours]);

  const onWheelSettled = useCallback(() => setPhase('countdown'), []);

  const onCountdownDone = useCallback(async () => {
    setPhase('reveal');
    if (!teamState) return;
    // Publishing to the projector happens when the animation finishes, not when the phone first
    // learned the answer. If this call fails the result is unaffected — it is already permanent on the
    // server — so the reveal is shown regardless and the admin can publish on the team's behalf.
    await run((service) => service.completeRevealForToken(token));
  }, [teamState, run, token]);

  if (resource.loading && !teamState) {
    return <TeamShell connection={connection}><p className="team__note">Connecting…</p></TeamShell>;
  }

  // No usable state at all: show a controlled failure, never a developer error. The wording is careful
  // never to suggest a different colour could result from trying again.
  if (!teamState) {
    return (
      <TeamShell connection={connection}>
        <ConnectionNotice
          failure={resource.failure}
          audience="team"
          onRetry={resource.reload}
          busy={resource.loading}
        />
        {!resource.failure && (
          <ErrorNote message={resource.error ?? 'This draw link is not recognised.'} />
        )}
      </TeamShell>
    );
  }

  const alreadyRevealed = teamState.revealState !== 'UNREVEALED';

  if (phase === 'reveal' && target) {
    return (
      <TeamShell wide connection={connection}>
        <RevealStage
          colour={target}
          batchName={teamState.batch.displayName}
          badgeInitials={teamState.batch.badgeInitials}
          headline="Your official colour"
          replay={{ label: 'Watch again', onReplay: replay }}
        />
      </TeamShell>
    );
  }

  if (phase === 'gate' && alreadyRevealed && teamState.colour) {
    // Only reached when the wheel could not show this colour — a slot deactivated after the draw, say.
    // The ordinary path is the auto-played reveal above, so this stays a fallback rather than a screen
    // anybody is expected to see.
    if (wheelUnavailable) {
      return (
        <TeamShell wide connection={connection}>
          <RevealStage
            colour={teamState.colour}
            batchName={teamState.batch.displayName}
            badgeInitials={teamState.batch.badgeInitials}
            headline="Your official colour"
            {...(teamState.revealedAt
              ? { footnote: `Revealed at ${formatTime(teamState.revealedAt)}` }
              : {})}
            replay={{ label: 'Watch again', onReplay: replay }}
          />
        </TeamShell>
      );
    }

    // The instant between mounting and the effect above opening the wheel. Deliberately says nothing about
    // records or states — from here on the leader is performing a reveal, not reading one.
    return (
      <TeamShell connection={connection}>
        <div className="team__gate">
          <div className="team__identity">
            <BatchBadge initials={teamState.batch.badgeInitials} size="lg" />
            <h1 className="team__batch">{teamState.batch.displayName}</h1>
          </div>
          <p className="team__status team__status--sealed">Opening the draw…</p>
        </div>
      </TeamShell>
    );
  }

  if (phase === 'gate') {
    return (
      <TeamShell connection={connection}>
        <TeamGate
          teamState={teamState}
          error={actionError}
          onEnter={() => setPhase('wheel')}
          onMarkReady={() => run((service) => service.markReady(token))}
        />
      </TeamShell>
    );
  }

  return (
    <TeamShell wide connection={connection}>
      <div className="team__stage">
        <div className="team__wheel">
          <Suspense fallback={<p className="team__note">Preparing the wheel…</p>}>
            <WheelScene
              colours={wheelColours}
              spin={spin}
              textureResolution={textureResolution}
              onSettled={onWheelSettled}
            />
          </Suspense>
          {phase === 'wheel' && (
            <button
              type="button"
              className="spin-button"
              onClick={startSpin}
              disabled={actionBusy}
              aria-label="Spin the wheel to reveal your official jersey colour"
            >
              {actionBusy ? '…' : 'SPIN'}
            </button>
          )}
          {phase === 'countdown' && target && (
            <div className="team__countdown">
              <Countdown colourNumber={target.colourNumber} onDone={onCountdownDone} />
            </div>
          )}
        </div>

        <div className="team__stage-foot">
          <BatchBadge initials={teamState.batch.badgeInitials} />
          <span className="team__stage-batch">{teamState.batch.displayName}</span>
        </div>

        <p className="team__hint">
          {phase === 'wheel'
            ? 'Reveal your official jersey colour'
            : phase === 'spinning'
              ? 'Revealing…'
              : ''}
        </p>
        {actionFailure ? (
          <ConnectionNotice failure={actionFailure} audience="team" />
        ) : (
          <ErrorNote message={actionError} />
        )}
      </div>
    </TeamShell>
  );
}

function TeamGate({
  teamState,
  error,
  onEnter,
  onMarkReady,
}: {
  teamState: TeamState;
  error: string | null;
  onEnter: () => void;
  onMarkReady: () => void;
}) {
  const { drawStatus, attendanceStatus, participationStatus, waitingForCategory } = teamState;

  if (waitingForCategory) {
    const waitingLabel = waitingForCategory === 'SENIOR' ? 'Senior' : 'Junior';
    const ownLabel = teamState.category === 'JUNIOR' ? 'Junior' : teamState.category === 'SENIOR' ? 'Senior' : 'Your';
    return (
      <div className="team__gate">
        <div className="team__identity">
          <BatchBadge initials={teamState.batch.badgeInitials} size="lg" />
          <h1 className="team__batch">{teamState.batch.displayName}</h1>
        </div>
        <p className="team__status team__status--sealed">
          {ownLabel.toUpperCase()} DRAW WAITING
        </p>
        <p className="team__note">
          {waitingLabel} Jersey Colour Draw is currently in progress.
        </p>
        {teamState.waitingForAllocated > 0 && (
          <p className="team__note">
            {teamState.waitingForRevealed} of {teamState.waitingForAllocated} revealed so far.
            Keep this page open — it unlocks when that round finishes.
          </p>
        )}
        <ErrorNote message={error} />
      </div>
    );
  }

  return (
    <div className="team__gate">
      <div className="team__identity">
        <BatchBadge initials={teamState.batch.badgeInitials} size="lg" />
        <h1 className="team__batch">{teamState.batch.displayName}</h1>
      </div>

      {participationStatus !== 'ELIGIBLE' ? (
        <>
          <p className="team__status team__status--muted">Not participating</p>
          <p className="team__note">
            This batch is recorded as {participationStatus.toLowerCase()} for this draw. Speak to the
            committee if that is wrong.
          </p>
        </>
      ) : drawStatus === 'DRAFT' || drawStatus === 'READY_FOR_DRAW' ? (
        <>
          <p className="team__status">🔒 Waiting for the official draw</p>
          <p className="team__note">
            The committee has not locked the draw yet. Keep this page open — it will update on its
            own.
          </p>
          {attendanceStatus !== 'READY' && (
            <button type="button" className="button button--primary" onClick={onMarkReady}>
              I&apos;m here — mark me ready
            </button>
          )}
        </>
      ) : drawStatus === 'LOCKED' ? (
        <>
          <p className="team__status team__status--sealed">Official draw locked ✓</p>
          <p className="team__note">
            Your jersey colour has been securely allocated. Waiting for the ceremony to open.
          </p>
          {attendanceStatus !== 'READY' && (
            <button type="button" className="button button--primary" onClick={onMarkReady}>
              I&apos;m here — mark me ready
            </button>
          )}
        </>
      ) : drawStatus === 'LIVE' && attendanceStatus !== 'READY' ? (
        <>
          <p className="team__status team__status--sealed">Official draw locked ✓</p>
          <p className="team__note">
            Your colour is allocated and waiting. Confirm you are at the venue to reveal it.
          </p>
          <button type="button" className="button button--primary" onClick={onMarkReady}>
            I&apos;m here — mark me ready
          </button>
        </>
      ) : drawStatus === 'LIVE' ? (
        <>
          <p className="team__status team__status--sealed">Official draw locked ✓</p>
          <p className="team__note">Your jersey colour has been securely allocated.</p>
          <button type="button" className="button button--enter" onClick={onEnter}>
            Enter draw
          </button>
        </>
      ) : (
        <>
          <p className="team__status">Draw {drawStatus.toLowerCase()}</p>
          <p className="team__note">The ceremony is not open.</p>
        </>
      )}

      <ErrorNote message={error} />
    </div>
  );
}

function TeamShell({
  children,
  wide = false,
  connection,
}: {
  children: React.ReactNode;
  wide?: boolean;
  connection?: LiveConnectionState;
}) {
  return (
    <div className={`team ${wide ? 'team--wide' : ''}`}>
      <Masthead caption="Official Jersey Colour Draw" compact />
      {connection && <LiveIndicator state={connection} />}
      {children}
    </div>
  );
}

/**
 * A quiet indicator, deliberately not a blocker.
 *
 * It tells a leader whether the screen is updating itself, and nothing more. SPIN stays enabled while this
 * says "Reconnecting" — the reveal is a REST call, and the socket only decides how quickly the projector
 * finds out about it.
 */
function LiveIndicator({ state }: { state: LiveConnectionState }) {
  const label =
    state === 'CONNECTED'
      ? 'Connected'
      : state === 'RECONNECTING'
        ? 'Reconnecting…'
        : state === 'CONNECTING'
          ? 'Connecting…'
          : 'Offline';

  return (
    <p className={`live-dot live-dot--${state.toLowerCase()}`} role="status">
      <span className="live-dot__dot" aria-hidden />
      {label}
    </p>
  );
}

function formatTime(iso: string): string {
  return new Date(iso).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
}
