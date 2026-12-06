import { lazy, type ReactNode, Suspense } from 'react';
import { createBrowserRouter } from 'react-router';
import { RouteErrorBoundary } from './components/RouteErrorBoundary';
import { AppShell } from './layouts/AppShell';
import { HomePage } from './pages/HomePage';

const ScenarioDetailPage = lazy(() =>
  import('./pages/ScenarioDetailPage').then((m) => ({ default: m.ScenarioDetailPage })),
);
const NewRunPage = lazy(() =>
  import('./pages/NewRunPage').then((m) => ({ default: m.NewRunPage })),
);
const RunHistoryPage = lazy(() =>
  import('./pages/RunHistoryPage').then((m) => ({ default: m.RunHistoryPage })),
);
const RunMonitorPage = lazy(() =>
  import('./pages/RunMonitorPage').then((m) => ({ default: m.RunMonitorPage })),
);
const RunDetailPage = lazy(() =>
  import('./pages/RunDetailPage').then((m) => ({ default: m.RunDetailPage })),
);
const ComparePage = lazy(() =>
  import('./pages/ComparePage').then((m) => ({ default: m.ComparePage })),
);
const ReplayPage = lazy(() =>
  import('./pages/ReplayPage').then((m) => ({ default: m.ReplayPage })),
);
const AdminPage = lazy(() => import('./pages/AdminPage').then((m) => ({ default: m.AdminPage })));
const NotFoundPage = lazy(() =>
  import('./pages/NotFoundPage').then((m) => ({ default: m.NotFoundPage })),
);

function PageSkeleton() {
  return (
    <div className="mx-auto max-w-6xl space-y-6">
      <div className="h-24 animate-pulse rounded-2xl bg-slate-900" />
      <div className="h-64 animate-pulse rounded-xl bg-slate-900" />
    </div>
  );
}

function LazyPage({ children }: { children: ReactNode }) {
  return <Suspense fallback={<PageSkeleton />}>{children}</Suspense>;
}

export const router = createBrowserRouter([
  {
    path: '/',
    element: <AppShell />,
    errorElement: <RouteErrorBoundary />,
    children: [
      {
        index: true,
        element: <HomePage />,
      },
      {
        path: 'scenarios/:scenarioId',
        element: (
          <LazyPage>
            <ScenarioDetailPage />
          </LazyPage>
        ),
      },
      {
        path: 'scenarios/:scenarioId/new',
        element: (
          <LazyPage>
            <NewRunPage />
          </LazyPage>
        ),
      },
      {
        path: 'runs',
        element: (
          <LazyPage>
            <RunHistoryPage />
          </LazyPage>
        ),
      },
      {
        path: 'runs/:runId/monitor',
        element: (
          <LazyPage>
            <RunMonitorPage />
          </LazyPage>
        ),
      },
      {
        path: 'runs/:runId',
        element: (
          <LazyPage>
            <RunDetailPage />
          </LazyPage>
        ),
      },
      {
        path: 'compare',
        element: (
          <LazyPage>
            <ComparePage />
          </LazyPage>
        ),
      },
      {
        path: 'replays/:runId',
        element: (
          <LazyPage>
            <ReplayPage />
          </LazyPage>
        ),
      },
      {
        path: 'admin',
        element: (
          <LazyPage>
            <AdminPage />
          </LazyPage>
        ),
      },
      {
        path: '*',
        element: (
          <LazyPage>
            <NotFoundPage />
          </LazyPage>
        ),
      },
    ],
  },
]);
