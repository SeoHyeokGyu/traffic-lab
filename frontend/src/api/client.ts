import type {
  CreateRunsRequest,
  KillSwitch,
  RunBatch,
  RunPage,
  RunSummary,
  ScenarioDetail,
  ScenarioSummary,
} from './contract';
import {
  createMockRuns,
  getMockKillSwitch,
  getMockRunById,
  getMockRuns,
  getMockScenarioDetail,
  getMockScenarios,
} from './mock';

const USE_MOCK = import.meta.env.VITE_USE_MOCK !== 'false';

async function fetchJson<T>(url: string, init?: RequestInit): Promise<T> {
  const response = await fetch(url, {
    headers: { 'Content-Type': 'application/json', ...init?.headers },
    ...init,
  });
  if (!response.ok) {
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

  async listRuns(page = 0): Promise<RunPage> {
    if (USE_MOCK) {
      const items = getMockRuns();
      return { items, page, size: 20, total: items.length };
    }
    return fetchJson<RunPage>(`/api/runs?page=${page}`);
  },

  async getRun(runId: string): Promise<RunSummary | null> {
    if (USE_MOCK) return getMockRunById(runId);
    try {
      return await fetchJson<RunSummary>(`/api/runs/${encodeURIComponent(runId)}`);
    } catch {
      return null;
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
};
