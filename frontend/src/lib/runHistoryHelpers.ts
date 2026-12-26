import type { RunSummary } from '../api/contract';

export type PeriodFilter = 'ALL' | 'TODAY' | '7D' | '30D';
export type RecordingFilter = 'ALL' | 'RECORDED' | 'UNRECORDED';

export interface BatchGroup {
  batchId: string;
  runs: RunSummary[];
  isBatch: boolean;
}

const DAY_MS = 24 * 60 * 60 * 1000;

/**
 * 실행 요청 시각이 선택한 기간 필터에 포함되는지 판정한다.
 */
export function matchesPeriod(
  createdAt: string,
  period: PeriodFilter,
  nowMs: number = Date.now(),
): boolean {
  if (period === 'ALL') return true;
  const createdMs = new Date(createdAt).getTime();
  if (Number.isNaN(createdMs)) return false;

  if (period === 'TODAY') {
    const startOfToday = new Date(nowMs);
    startOfToday.setHours(0, 0, 0, 0);
    return createdMs >= startOfToday.getTime();
  }
  const days = period === '7D' ? 7 : 30;
  return createdMs >= nowMs - days * DAY_MS;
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
