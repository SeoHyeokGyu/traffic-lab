import type { RunListFilter, RunPage, RunState, RunSummary } from '../api/contract';

export type PeriodFilter = 'ALL' | 'TODAY' | '7D' | '30D';
export type RecordingFilter = 'ALL' | 'RECORDED' | 'UNRECORDED';

/** 서버로 보내는 조건. 'ALL' 은 조건이 없는 것이다. */
export interface HistoryChoice {
  scenario: string;
  strategy: string;
  state: RunState | 'ALL';
  period: PeriodFilter;
}

/** 지금 읽는 조건과 페이지. 둘을 한 값으로 두어 조건만 바뀌고 페이지가 남는 일을 막는다. */
export interface HistoryQuery {
  choice: HistoryChoice;
  page: number;
}

/** 시나리오 id 마다의 전략 id. */
export type StrategiesByScenario = Readonly<Record<string, readonly string[]>>;

export const MAX_COMPARE_RUNS = 4;

export interface BatchGroup {
  batchId: string;
  runs: RunSummary[];
  isBatch: boolean;
}

const DAY_MS = 24 * 60 * 60 * 1000;

/** 기간 필터의 시작 시각. '오늘'은 브라우저 시간대의 자정이고, 전체 기간이면 없다. */
export function periodStart(period: PeriodFilter, nowMs: number = Date.now()): Date | undefined {
  switch (period) {
    case 'ALL':
      return undefined;
    case 'TODAY': {
      const midnight = new Date(nowMs);
      midnight.setHours(0, 0, 0, 0);
      return midnight;
    }
    case '7D':
      return new Date(nowMs - 7 * DAY_MS);
    case '30D':
      return new Date(nowMs - 30 * DAY_MS);
  }
}

/** 화면에서 고른 조건을 `GET /api/runs` 의 조건으로 바꾼다. 'ALL' 은 보내지 않는다. */
export function toRunFilter(choice: HistoryChoice, nowMs: number = Date.now()): RunListFilter {
  const from = periodStart(choice.period, nowMs);
  return {
    ...(choice.scenario !== 'ALL' && { scenario: choice.scenario }),
    ...(choice.strategy !== 'ALL' && { strategy: choice.strategy }),
    ...(choice.state !== 'ALL' && { status: choice.state }),
    ...(from && { from: from.toISOString() }),
  };
}

/** 조건을 바꾼다. 앞 조건의 페이지 번호는 뜻이 없어 첫 페이지로 돌아간다. */
export function withChoice(query: HistoryQuery, patch: Partial<HistoryChoice>): HistoryQuery {
  return { choice: { ...query.choice, ...patch }, page: 0 };
}

/** 그사이 실험이 지워져 페이지가 끝을 넘었으면 대신 읽을 마지막 페이지. 그대로 보여도 되면 undefined. */
export function pageToReadInstead(page: number, result: RunPage): number | undefined {
  const lastPage = lastPageOf(result.total, result.size);
  return result.items.length === 0 && page > lastPage ? lastPage : undefined;
}

/** 총 건수에서 마지막 페이지 번호(0부터)를 구한다. */
export function lastPageOf(total: number, pageSize: number): number {
  return Math.max(0, Math.ceil(total / pageSize) - 1);
}

/**
 * 받은 실험의 전략을 시나리오별로 쌓는다. 서버가 거른 결과에는 고른 전략만 있어, 쌓지 않으면 다른 전략을 고를 수 없다.
 * 새로 본 것이 없으면 같은 객체를 돌려준다.
 */
export function addSeenStrategies(
  seen: StrategiesByScenario,
  runs: RunSummary[],
): StrategiesByScenario {
  let next = seen;
  for (const { scenarioId, strategy } of runs) {
    const known = next[scenarioId] ?? [];
    if (!known.includes(strategy.strategyId)) {
      next = { ...next, [scenarioId]: [...known, strategy.strategyId] };
    }
  }
  return next;
}

/** 고를 수 있는 전략. 이력에서 본 전략에 manifest 의 전략을 합친다. */
export function strategyOptions(
  seen: StrategiesByScenario,
  manifests: StrategiesByScenario,
  scenario: string,
): string[] {
  const strategies = [seen, manifests].flatMap((source) =>
    scenario === 'ALL' ? Object.values(source).flat() : (source[scenario] ?? []),
  );
  return Array.from(new Set(strategies)).sort();
}

/** 비교할 실험을 고르거나 뺀다. 이미 네 개면 더 고르지 않는다. */
export function toggleSelected(selected: RunSummary[], run: RunSummary): RunSummary[] {
  if (selected.some((other) => other.runId === run.runId)) {
    return selected.filter((other) => other.runId !== run.runId);
  }
  return selected.length >= MAX_COMPARE_RUNS ? selected : [...selected, run];
}

export function hasMixedScenarios(selected: RunSummary[]): boolean {
  return new Set(selected.map((run) => run.scenarioId)).size > 1;
}

/**
 * 같은 batchId 를 가진 반복 실행들을 하나의 그룹으로 묶는다.
 * 화면에 나타난 순서를 유지하되, 묶음 내부는 batchIndex 오름차순으로 정렬한다.
 */
export function groupRunsByBatch(runs: RunSummary[]): BatchGroup[] {
  const groups = new Map<string, RunSummary[]>();
  const order: string[] = [];

  for (const run of runs) {
    const key = run.batchId || run.runId;
    const existing = groups.get(key);
    if (existing) {
      existing.push(run);
    } else {
      groups.set(key, [run]);
      order.push(key);
    }
  }

  return order.map((batchId) => {
    const items = groups.get(batchId) ?? [];
    const sorted =
      items.length > 1
        ? [...items].sort((a, b) => {
            const ai = a.batchIndex ?? Number.MAX_SAFE_INTEGER;
            const bi = b.batchIndex ?? Number.MAX_SAFE_INTEGER;
            if (ai !== bi) return ai - bi;
            return new Date(a.createdAt).getTime() - new Date(b.createdAt).getTime();
          })
        : items;
    return {
      batchId,
      runs: sorted,
      isBatch: sorted.length > 1,
    };
  });
}
