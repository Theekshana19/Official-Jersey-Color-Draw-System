import { Suspense, lazy } from 'react';
import { BrowserRouter, Navigate, Route, Routes } from 'react-router-dom';
import { DrawServiceProvider } from './DrawServiceProvider';
import { LandingPage } from '@/pages/LandingPage';
import { AdminLayout } from '@/pages/admin/AdminLayout';
import { AdminDashboard } from '@/pages/admin/AdminDashboard';
import { AdminBatches } from '@/pages/admin/AdminBatches';
import { AdminColours } from '@/pages/admin/AdminColours';
import { AdminDrawSetup } from '@/pages/admin/AdminDrawSetup';
import { AdminLiveControl } from '@/pages/admin/AdminLiveControl';
import { AdminCeremonyConsole } from '@/pages/admin/AdminCeremonyConsole';
// COMMITTEE_TEST_ONLY: remove this import with the fairness test.
import { AdminFairnessTest } from '@/pages/admin/AdminFairnessTest';
import { TeamDrawPage } from '@/pages/team/TeamDrawPage';
import { ProjectorPage } from '@/pages/live/ProjectorPage';

// Developer tool, and it pulls in Three.js. Kept out of everyone else's bundle.
const WheelPrototype = lazy(() =>
  import('@/pages/WheelPrototype').then((module) => ({ default: module.WheelPrototype })),
);

/**
 * One application, three surfaces. They share the domain model, the service seam, the branding and
 * the wheel, and differ only in layout — which is why the admin locking a draw in one tab lights up
 * the team and projector tabs without any extra plumbing.
 */
export function AppRouter() {
  return (
    <DrawServiceProvider>
      <BrowserRouter>
        <Routes>
          <Route path="/" element={<LandingPage />} />

          <Route path="/admin" element={<AdminLayout />}>
            <Route index element={<AdminDashboard />} />
            <Route path="batches" element={<AdminBatches />} />
            <Route path="colours" element={<AdminColours />} />
            <Route path="draw" element={<AdminDrawSetup />} />
            <Route path="ceremony" element={<AdminCeremonyConsole />} />
            <Route path="live" element={<AdminLiveControl />} />
            {/* COMMITTEE_TEST_ONLY: remove this route with the fairness test. */}
            <Route path="fairness-test" element={<AdminFairnessTest />} />
          </Route>

          <Route path="/draw/:token" element={<TeamDrawPage />} />
          <Route path="/live" element={<ProjectorPage />} />
          <Route
            path="/dev/wheel"
            element={
              <Suspense fallback={null}>
                <WheelPrototype />
              </Suspense>
            }
          />

          <Route path="*" element={<Navigate to="/" replace />} />
        </Routes>
      </BrowserRouter>
    </DrawServiceProvider>
  );
}
