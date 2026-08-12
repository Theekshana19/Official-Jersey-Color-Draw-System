import { useState } from 'react';
import { NavLink, Outlet } from 'react-router-dom';
import { useDrawAction, useDrawResource, useDrawService } from '@/app/DrawServiceProvider';
import { useAdminSession } from '@/app/adminSession';
import { ConfirmModal } from '@/components/ui/ConfirmModal';
import { DrawStatusPill, Masthead } from '@/components/ui/Primitives';
import { AdminSignIn } from './AdminSignIn';

const NAV = [
  { to: '/admin', label: 'Dashboard', end: true },
  { to: '/admin/batches', label: 'Batches' },
  { to: '/admin/colours', label: 'Jerseys & colours' },
  { to: '/admin/draw', label: 'Official draw' },
  { to: '/admin/ceremony', label: 'Ceremony console' },
  { to: '/admin/live', label: 'Live control' },
];

export function AdminLayout() {
  const service = useDrawService();
  const { signedIn, username, signOut } = useAdminSession();

  // Mock mode has no server to authenticate against, so it goes straight in.
  if (service.mode === 'api' && !signedIn) {
    return <AdminSignIn />;
  }
  return <AdminShell username={username} onSignOut={signOut} />;
}

function AdminShell({
  username,
  onSignOut,
}: {
  username: string | null;
  onSignOut: () => void;
}) {
  const service = useDrawService();
  const event = useDrawResource((service) => service.getEventOverview());
  const { run, busy } = useDrawAction();
  const [confirmStartNew, setConfirmStartNew] = useState(false);

  const canStartNew =
    event.data?.canStartNew === true || event.data?.eventStatus === 'COMPLETED';
  const seniorRound = event.data?.rounds.find((round) => round.category === 'SENIOR');

  return (
    <div className="admin">
      <aside className="admin__rail">
        <div className="admin__brand">
          <Masthead compact />
        </div>

        <nav className="admin__nav">
          {NAV.map((item) => (
            <NavLink
              key={item.to}
              to={item.to}
              end={item.end ?? false}
              className={({ isActive }) => `admin__nav-link ${isActive ? 'is-active' : ''}`}
            >
              {item.label}
            </NavLink>
          ))}
        </nav>

        <div className="admin__rail-foot">
          {seniorRound && (
            <>
              <span className="admin__rail-label">{seniorRound.drawCode}</span>
              <DrawStatusPill status={seniorRound.status} />
            </>
          )}

          {canStartNew && (
            <button
              type="button"
              className="button button--primary button--small"
              disabled={busy}
              onClick={() => setConfirmStartNew(true)}
            >
              Start New
            </button>
          )}

          <a className="admin__rail-link" href="/live" target="_blank" rel="noreferrer">
            Open projector screen ↗
          </a>

          {service.mode === 'mock' ? (
            <button
              type="button"
              className="button button--ghost button--small"
              onClick={() => {
                if (
                  window.confirm(
                    'Reset the mock draw back to a freshly seeded DRAFT? This discards the current rehearsal.',
                  )
                ) {
                  void run((service) => service.resetToSeed());
                }
              }}
            >
              Reset rehearsal
            </button>
          ) : (
            <>
              {username && <span className="admin__rail-label">Signed in as {username}</span>}
              <button type="button" className="button button--ghost button--small" onClick={onSignOut}>
                Sign out
              </button>
            </>
          )}

          {service.mode === 'mock' && (
            <span className="admin__rail-warning">Mock mode — not the real draw</span>
          )}
        </div>
      </aside>

      <main className="admin__main">
        <Outlet />
      </main>

      <ConfirmModal
        open={confirmStartNew}
        title="Start a new ceremony?"
        confirmLabel="Start new ceremony"
        tone="default"
        busy={busy}
        onCancel={() => setConfirmStartNew(false)}
        onConfirm={() => {
          void run((svc) => svc.startNewCeremony()).then(() => setConfirmStartNew(false));
        }}
      >
        <p>
          The completed Senior/Junior ceremony leaves the live screens. A brand-new{' '}
          <strong>DRAFT</strong> pair opens so you can lock and spin again.
        </p>
        <ul className="modal__list">
          <li>admin, ceremony, and projector switch to the new DRAFT rounds</li>
          <li>batches and colours stay; attendance starts not-ready</li>
          <li>old results stay archived in the database (not shown as current)</li>
        </ul>
      </ConfirmModal>
    </div>
  );
}
