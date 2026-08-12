import { useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { useDrawResource, useDrawService } from '@/app/DrawServiceProvider';
import type { BatchSummary } from '@/services/contracts/DrawService';
import {
  AttendancePill,
  BatchBadge,
  DrawStatusPill,
  Masthead,
  Panel,
  RevealPill,
} from '@/components/ui/Primitives';

/**
 * Rehearsal entry point. Not part of the real product — at the event each leader arrives through
 * their own QR code and never sees this page. It exists so the whole ceremony can be walked through
 * on one laptop, which is what Phase 2 is for.
 */
export function LandingPage() {
  const overview = useDrawResource((service) => service.getAdminOverview());
  const batches = useDrawResource((service) => service.listBatches());
  const service = useDrawService();

  return (
    <div className="landing">
      <Masthead caption="Official Jersey Colour Draw" />

      <div className="landing__status">
        {overview.data && (
          <>
            <span className="landing__draw-id">{overview.data.publicDrawId}</span>
            <DrawStatusPill status={overview.data.status} />
          </>
        )}
      </div>

      <div className="landing__surfaces">
        <Link to="/admin" className="surface-card">
          <span className="surface-card__title">Control centre</span>
          <span className="surface-card__note">
            Batches, colour slots, validation, lock &amp; start, live control
          </span>
        </Link>
        <Link to="/live" className="surface-card">
          <span className="surface-card__title">Projector screen</span>
          <span className="surface-card__note">
            Audience display for a 1920×1080 screen — open this in a second window
          </span>
        </Link>
        <Link to="/dev/wheel" className="surface-card surface-card--muted">
          <span className="surface-card__title">Wheel test harness</span>
          <span className="surface-card__note">
            Landing accuracy, face alignment self-check and frame rate
          </span>
        </Link>
      </div>

      <Panel title="Team leader links">
        {service.mode === 'api' ? (
          <>
            <p className="panel__note">
              Team links are issued by the server and shown once. Generate them in the control centre under{' '}
              <Link className="landing__inline-link" to="/admin/batches">
                Batches → Generate access link
              </Link>
              , then open one in another window or on a phone.
            </p>
            <div className="landing__teams">
              {(batches.data ?? [])
                .filter((batch) => batch.active)
                .map((batch) => (
                <div key={batch.id} className="team-link team-link--static">
                  <BatchBadge initials={batch.badgeInitials} size="sm" />
                  <span className="team-link__name">{batch.displayName}</span>
                  <AttendancePill status={batch.attendanceStatus} />
                  <RevealPill state={batch.revealState} />
                </div>
              ))}
            </div>
          </>
        ) : (
          <>
            <p className="panel__note">
              Mock mode issues links locally so a rehearsal needs no sign-in. Open one in another window —
              or on a phone using the Network URL — to take a team through the draw.
            </p>
            <div className="landing__teams">
              {(batches.data ?? [])
                .filter((batch) => batch.active)
                .map((batch) => (
                <MockTeamLink key={batch.id} batch={batch} />
              ))}
            </div>
          </>
        )}
      </Panel>
    </div>
  );
}

/** Mock-mode convenience: issues a link on click and opens the team screen with it. */
function MockTeamLink({ batch }: { batch: BatchSummary }) {
  const service = useDrawService();
  const navigate = useNavigate();
  const [busy, setBusy] = useState(false);

  return (
    <button
      type="button"
      className="team-link team-link--button"
      disabled={busy}
      onClick={() => {
        setBusy(true);
        void service
          .issueTeamAccess(batch.id)
          .then((link) => navigate(link.drawPath))
          .finally(() => setBusy(false));
      }}
    >
      <BatchBadge initials={batch.badgeInitials} size="sm" />
      <span className="team-link__name">{batch.displayName}</span>
      <AttendancePill status={batch.attendanceStatus} />
      <RevealPill state={batch.revealState} />
    </button>
  );
}
