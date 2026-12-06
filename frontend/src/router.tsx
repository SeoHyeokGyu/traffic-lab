import { createBrowserRouter } from 'react-router';
import { PlaceholderPage } from './components/PlaceholderPage';
import { AppShell } from './layouts/AppShell';
import { HomePage } from './pages/HomePage';
import { NewRunPage } from './pages/NewRunPage';
import { RunMonitorPage } from './pages/RunMonitorPage';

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
        element: (
          <PlaceholderPage
            screenId="S-02"
            title="시나리오 상세"
            description="문제 설명, 전략별 비교 축, 지표 정의 및 공개 녹화 목록을 제공합니다."
            plannedItems={[
              'manifest 기반 마크다운 문제·전략·지표 설명 렌더링',
              '응답 분류 기준(성공 / 거절 / 경합 실패 / 실패) 안내',
              '해당 시나리오의 대표 녹화 및 공개 녹화 목록',
            ]}
          />
        ),
      },
      {
        path: 'scenarios/:scenarioId/new',
        element: <NewRunPage />,
      },
      {
        path: 'runs',
        element: (
          <PlaceholderPage
            screenId="S-06"
            title="실행 이력"
            description="필터·정렬과 비교 대상 선택을 지원하는 전체 실험 목록 화면입니다."
            plannedItems={[
              '시나리오·전략·상태·기간·실행자 필터 및 지표 정렬',
              '반복 실행 묶음 접기/펼치기',
              '같은 시나리오 실험 2~4개 선택 후 비교 화면 이동',
            ]}
          />
        ),
      },
      {
        path: 'runs/:runId/monitor',
        element: <RunMonitorPage />,
      },
      {
        path: 'runs/:runId',
        element: (
          <PlaceholderPage
            screenId="S-05"
            title="결과 상세"
            description="완료된 실험의 설정, 요약 지표, 정합성 검증 결과 및 전체 시계열 차트를 표시합니다."
            plannedItems={[
              '요약 지표 카드 (평균/최대 TPS, p50/p95/p99, 에러·거절·경합 실패율)',
              '정합성 검증 통과/실패 결과 및 불일치 예시 목록',
              '전체 1초 단위 시계열 차트 및 종료 사유',
            ]}
          />
        ),
      },
      {
        path: 'compare',
        element: (
          <PlaceholderPage
            screenId="S-07"
            title="실행 비교"
            description="같은 시나리오의 실험 2~4개를 나란히 비교하고 조건 차이를 경고합니다."
            plannedItems={[
              '요약 지표 비교 표 및 기준 실험 대비 변화율',
              '시계열 지표 겹쳐 그리기 차트',
              '부하 조건·자원 상한 차이 경고 및 URL 공유',
            ]}
          />
        ),
      },
      {
        path: 'replays/:runId',
        element: (
          <PlaceholderPage
            screenId="S-08"
            title="녹화 재생"
            description="완료되어 공개된 녹화 실험을 1배·2배·4배속으로 재생합니다."
            plannedItems={[
              '실행 모니터(S-04)와 동일한 차트 UI에서 저장된 시계열 재생',
              '일시 정지, 진행 막대 이동, 1/2/4배속 컨트롤',
              '"녹화된 결과" 배지 및 녹화 일시 상시 표시',
            ]}
          />
        ),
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
