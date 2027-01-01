import type {
  CreateRunsRequest,
  KillSwitch,
  MetricSample,
  RunBatch,
  RunDetail,
  RunListFilter,
  RunPage,
  RunSummary,
  ScenarioDetail,
  ScenarioSummary,
} from './contract';
import { parseProblemResponse } from './errors';
import {
  createMockRuns,
  deleteMockRun,
  engageMockKillSwitch,
  getMockKillSwitch,
  getMockRecordingMap,
  getMockRunById,
  getMockRunPage,
  getMockSafetyHistory,
  getMockScenarioDetail,
  getMockScenarios,
  type RecordingMeta,
  releaseMockKillSwitch,
  type SafetyHistoryEvent,
  updateMockRecording,
} from './mock';
import { getMockRunDetail, getMockRunMetrics } from './mockDetails';

export type { RecordingMeta, SafetyHistoryEvent };

export type SubscriptionErrorCode = 'DEADLINE_PASSED' | 'LIMIT_EXCEEDED' | 'DUPLICATE_USER';

export interface SubscribeRequest {
  subscriptionId?: string;
  userId: string;
  quantity: number;
}

export interface SubscribeResponse {
  subscriptionId: string | null;
  status: string;
  errorCode: SubscriptionErrorCode | null;
  message: string;
}

export interface SubscribeCallResult {
  httpStatus: number;
  body: SubscribeResponse;
}

const USE_MOCK = import.meta.env.VITE_USE_MOCK === 'true';

async function fetchJson<T>(url: string, init?: RequestInit): Promise<T> {
  const response = await fetch(url, {
    headers: { 'Content-Type': 'application/json', ...init?.headers },
    ...init,
  });
  if (!response.ok) {
    // 서버가 이유를 적어 보낸 오류만 그대로 넘긴다. 프록시의 HTML 오류 페이지는 화면에 보일 내용이 아니다.
    if (response.headers.get('Content-Type')?.includes('json')) {
      const problem = await parseProblemResponse(response);
      if (problem.detail || problem.errors?.length) throw problem;
    }
    throw new Error(`API 오류 (${response.status}): ${url}`);
  }
  return (await response.json()) as T;
}

export const apiClient = {
  isMockMode: USE_MOCK,

  async listScenarios(): Promise<ScenarioSummary[]> {
    if (USE_MOCK) return getMockScenarios();
    return fetchJson<ScenarioSummary[]>('/api/scenarios');
  },

  async getScenario(scenarioId: string): Promise<ScenarioDetail | null> {
    if (USE_MOCK) return getMockScenarioDetail(scenarioId);
    try {
      return await fetchJson<ScenarioDetail>(`/api/scenarios/${encodeURIComponent(scenarioId)}`);
    } catch {
      return null;
    }
  },

  async listRuns(page = 0, filter: RunListFilter = {}): Promise<RunPage> {
    if (USE_MOCK) return getMockRunPage(page, filter);
    const query = new URLSearchParams({ page: String(page) });
    for (const [name, value] of Object.entries(filter)) {
      if (value) query.set(name, value);
    }
    return fetchJson<RunPage>(`/api/runs?${query}`);
  },

  async getRun(runId: string): Promise<RunSummary | null> {
    if (USE_MOCK) return getMockRunById(runId);
    try {
      return await fetchJson<RunSummary>(`/api/runs/${encodeURIComponent(runId)}`);
    } catch {
      return null;
    }
  },

  async getRunDetail(runId: string): Promise<RunDetail | null> {
    if (USE_MOCK) return getMockRunDetail(runId) ?? null;
    try {
      return await fetchJson<RunDetail>(`/api/runs/${encodeURIComponent(runId)}`);
    } catch {
      return null;
    }
  },

  async getRunMetrics(runId: string): Promise<MetricSample[]> {
    if (USE_MOCK) return getMockRunMetrics(runId);
    try {
      return await fetchJson<MetricSample[]>(`/api/runs/${encodeURIComponent(runId)}/metrics`);
    } catch {
      return [];
    }
  },

  async createRuns(request: CreateRunsRequest): Promise<RunBatch> {
    if (USE_MOCK) return createMockRuns(request);
    return fetchJson<RunBatch>('/api/runs', {
      method: 'POST',
      body: JSON.stringify(request),
    });
  },

  async getKillSwitch(): Promise<KillSwitch> {
    if (USE_MOCK) return getMockKillSwitch();
    return fetchJson<KillSwitch>('/api/kill-switch');
  },

  async engageKillSwitch(): Promise<KillSwitch> {
    if (USE_MOCK) return engageMockKillSwitch();
    return fetchJson<KillSwitch>('/api/kill-switch', { method: 'POST' });
  },

  async releaseKillSwitch(): Promise<KillSwitch> {
    if (USE_MOCK) return releaseMockKillSwitch();
    return fetchJson<KillSwitch>('/api/kill-switch', { method: 'DELETE' });
  },

  async listSafetyHistory(): Promise<SafetyHistoryEvent[]> {
    if (USE_MOCK) return getMockSafetyHistory();
    return [];
  },

  async getRecordingMap(): Promise<Record<string, RecordingMeta>> {
    if (USE_MOCK) return getMockRecordingMap();
    return {};
  },

  async updateRecording(
    runId: string,
    patch: Partial<RecordingMeta>,
  ): Promise<Record<string, RecordingMeta>> {
    if (USE_MOCK) return updateMockRecording(runId, patch);
    return {};
  },

  async deleteRun(runId: string): Promise<void> {
    if (USE_MOCK) {
      deleteMockRun(runId);
      return;
    }
    const response = await fetch(`/api/runs/${encodeURIComponent(runId)}`, {
      method: 'DELETE',
    });
    if (!response.ok) {
      throw new Error(`삭제 실패 (${response.status})`);
    }
  },

  /**
   * 청약 신청 API(POST /subscription/subscriptions)를 직접 호출한다.
   * 4xx 거절(DEADLINE_PASSED, LIMIT_EXCEEDED, DUPLICATE_USER)도 화면에서 확인할 수 있도록
   * 예외를 던지지 않고 HTTP 상태 코드와 응답 본문을 함께 반환한다.
   */
  async submitSubscription(request: SubscribeRequest): Promise<SubscribeCallResult> {
    const subscriptionId = request.subscriptionId ?? crypto.randomUUID();
    if (USE_MOCK) {
      if (!request.userId.trim()) {
        return {
          httpStatus: 400,
          body: {
            subscriptionId,
            status: 'REJECTED',
            errorCode: 'LIMIT_EXCEEDED',
            message: '사용자 ID가 비어 있습니다. (Mock)',
          },
        };
      }
      if (request.quantity < 1 || request.quantity > 100) {
        return {
          httpStatus: 400,
          body: {
            subscriptionId,
            status: 'REJECTED',
            errorCode: 'LIMIT_EXCEEDED',
            message: '청약 수량이 1인 한도(1~100)를 벗어났습니다. (Mock)',
          },
        };
      }
      return {
        httpStatus: 201,
        body: {
          subscriptionId,
          status: 'ACCEPTED',
          errorCode: null,
          message: '청약이 접수되었습니다. (Mock)',
        },
      };
    }

    const response = await fetch('/subscription/subscriptions', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ ...request, subscriptionId }),
    });
    const text = await response.text();
    let body: SubscribeResponse;
    try {
      body = JSON.parse(text) as SubscribeResponse;
    } catch {
      body = {
        subscriptionId,
        status: response.ok ? 'ACCEPTED' : 'ERROR',
        errorCode: null,
        message: text || `HTTP ${response.status}`,
      };
    }
    return { httpStatus: response.status, body };
  },
};
