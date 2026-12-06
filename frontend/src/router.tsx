import { createBrowserRouter } from 'react-router';
import { AppShell } from './layouts/AppShell';
import { AdminPage } from './pages/AdminPage';
import { ComparePage } from './pages/ComparePage';
import { HomePage } from './pages/HomePage';
import { NewRunPage } from './pages/NewRunPage';
import { ReplayPage } from './pages/ReplayPage';
import { RunDetailPage } from './pages/RunDetailPage';
import { RunHistoryPage } from './pages/RunHistoryPage';
import { RunMonitorPage } from './pages/RunMonitorPage';
import { ScenarioDetailPage } from './pages/ScenarioDetailPage';

export const router = createBrowserRouter([
  {
    path: '/',
    element: <AppShell />,
    children: [
      {
        index: true,
        element: <HomePage />,
      },
      {
        path: 'scenarios/:scenarioId',
        element: <ScenarioDetailPage />,
      },
      {
        path: 'scenarios/:scenarioId/new',
        element: <NewRunPage />,
      },
      {
        path: 'runs',
        element: <RunHistoryPage />,
      },
      {
        path: 'runs/:runId/monitor',
        element: <RunMonitorPage />,
      },
      {
        path: 'runs/:runId',
        element: <RunDetailPage />,
      },
      {
        path: 'compare',
        element: <ComparePage />,
      },
      {
        path: 'replays/:runId',
        element: <ReplayPage />,
      },
      {
        path: 'admin',
        element: <AdminPage />,
      },
    ],
  },
]);
