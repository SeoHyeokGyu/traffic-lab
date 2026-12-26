import { describe, expect, it } from 'vitest';
import type { RunSummary } from '../api/contract';
import { groupRunsByBatch, matchesPeriod } from './runHistoryHelpers';

function makeRun(
  runId: string,
  batchId: string,
  createdAt: string,
  batchIndex?: number,
): RunSummary {
  return {
    runId,
    batchId,
    batchIndex,
    scenarioId: 'subscription',
    strategy: { axisId: 'intake', strategyId: 'direct-db' },
    state: 'COMPLETED',
    requestedBy: 'operator',
    createdAt,
  };
}

describe('matchesPeriod', () => {
  const nowMs = new Date('2026-12-26T15:00:00Z').getTime();

  it('ALL 은 모든 날짜를 허용하고 잘못된 날짜는 거절한다', () => {
    expect(matchesPeriod('2025-01-01T00:00:00Z', 'ALL', nowMs)).toBe(true);
    expect(matchesPeriod('not-a-date', '7D', nowMs)).toBe(false);
  });

  it('TODAY, 7D, 30D 경계를 정확히 판정한다', () => {
    const startOfToday = new Date(nowMs);
    startOfToday.setHours(0, 0, 0, 0);
    const sameDayIso = new Date(startOfToday.getTime() + 60_000).toISOString();
    const yesterdayIso = new Date(startOfToday.getTime() - 60_000).toISOString();

    expect(matchesPeriod(sameDayIso, 'TODAY', nowMs)).toBe(true);
    expect(matchesPeriod(yesterdayIso, 'TODAY', nowMs)).toBe(false);

    const sixDaysAgo = new Date(nowMs - 6 * 24 * 60 * 60 * 1000).toISOString();
    const eightDaysAgo = new Date(nowMs - 8 * 24 * 60 * 60 * 1000).toISOString();
    expect(matchesPeriod(sixDaysAgo, '7D', nowMs)).toBe(true);
    expect(matchesPeriod(eightDaysAgo, '7D', nowMs)).toBe(false);

    const twentyDaysAgo = new Date(nowMs - 20 * 24 * 60 * 60 * 1000).toISOString();
    const fortyDaysAgo = new Date(nowMs - 40 * 24 * 60 * 60 * 1000).toISOString();
    expect(matchesPeriod(twentyDaysAgo, '30D', nowMs)).toBe(true);
    expect(matchesPeriod(fortyDaysAgo, '30D', nowMs)).toBe(false);
  });
});

describe('groupRunsByBatch', () => {
  it('단건 실행은 isBatch=false 로, 반복 묶음은 batchIndex 오름차순으로 묶는다', () => {
    const runs: RunSummary[] = [
      makeRun('r-single', 'b-single', '2026-12-26T12:00:00Z', 0),
      makeRun('r-b2', 'b-repeat', '2026-12-26T11:02:00Z', 2),
      makeRun('r-b0', 'b-repeat', '2026-12-26T11:00:00Z', 0),
      makeRun('r-b1', 'b-repeat', '2026-12-26T11:01:00Z', 1),
    ];

    const groups = groupRunsByBatch(runs);

    expect(groups).toHaveLength(2);
    expect(groups[0]).toMatchObject({ batchId: 'b-single', isBatch: false });
    expect(groups[0].runs.map((r) => r.runId)).toEqual(['r-single']);

    expect(groups[1]).toMatchObject({ batchId: 'b-repeat', isBatch: true });
    expect(groups[1].runs.map((r) => r.runId)).toEqual(['r-b0', 'r-b1', 'r-b2']);
  });
});
