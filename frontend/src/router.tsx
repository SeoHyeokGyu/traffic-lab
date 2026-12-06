import { createBrowserRouter } from 'react-router';
import { PlaceholderPage } from './components/PlaceholderPage';
import { AppShell } from './layouts/AppShell';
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
        path: 'login',
        element: (
          <PlaceholderPage
            screenId="S-09"
            title="로그인"
            description="패스키(WebAuthn) 기반 실행자·관리자 로그인 화면입니다."
            plannedItems={[
              'Spring Security WebAuthn 패스키 로그인 연동',
              '일회용 등록 링크를 통한 패스키 등록',
              '허용 목록 외 계정 차단 안내',
            ]}
          />
        ),
      },
      {
        path: 'admin',
        element: (
          <PlaceholderPage
            screenId="S-10"
            title="관리자"
            description="킬 스위치, 실행 상한 확인, 녹화 지정·공개 관리 및 결과 삭제 화면입니다."
            plannedItems={[
              '킬 스위치 켜기/끄기 (이중 확인 및 중단 이력 표시)',
              '적용 중인 실행 상한 및 대기열 제한 확인',
              '완료 실험 녹화 지정·공개 설정 및 결과 삭제',
            ]}
          />
        ),
      },
    ],
  },
]);
