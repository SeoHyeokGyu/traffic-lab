import { describe, expect, it } from 'vitest';
import type { RunSummary } from '../api/contract';
import {
  addSeenStrategies,
  groupRunsByBatch,
  hasMixedScenarios,
  lastPageOf,
  pageToReadInstead,
  periodStart,
  strategyOptions,
  toggleSelected,
  toRunFilter,
  withChoice,
} from './runHistoryHelpers';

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

const ALL = { scenario: 'ALL', strategy: 'ALL', state: 'ALL', period: 'ALL' } as const;

describe('periodStart', () => {
  const nowMs = new Date('2026-12-26T15:00:00Z').getTime();

  it('오늘은 브라우저 시간대의 자정부터다', () => {
    const start = periodStart('TODAY', nowMs);

    expect(start?.getTime()).toBeLessThanOrEqual(nowMs);
    expect([
      start?.getDate(),
      start?.getHours(),
      start?.getMinutes(),
      start?.getMilliseconds(),
    ]).toEqual([new Date(nowMs).getDate(), 0, 0, 0]);
  });

  it('최근 N일은 지금부터 거꾸로 센다', () => {
    expect(periodStart('7D', nowMs)?.toISOString()).toBe('2026-12-19T15:00:00.000Z');
    expect(periodStart('30D', nowMs)?.toISOString()).toBe('2026-11-26T15:00:00.000Z');
    expect(periodStart('ALL', nowMs)).toBeUndefined();
  });
});

describe('toRunFilter', () => {
  const nowMs = new Date('2026-12-26T15:00:00Z').getTime();

  it('전체로 둔 조건은 보내지 않는다', () => {
    expect(toRunFilter(ALL, nowMs)).toEqual({});
  });

  it('고른 조건을 서버의 이름과 UTC 시각으로 바꾼다', () => {
    const choice = {
      scenario: 'ticketing',
      strategy: 'no-lock',
      state: 'FAILED',
      period: '7D',
    } as const;

    expect(toRunFilter(choice, nowMs)).toEqual({
      scenario: 'ticketing',
      strategy: 'no-lock',
      status: 'FAILED',
      from: '2026-12-19T15:00:00.000Z',
    });
  });
});

describe('전략 목록', () => {
  const ticketing = (strategyId: string): RunSummary => ({
    ...makeRun(strategyId, strategyId, '2026-12-26T12:00:00Z'),
    scenarioId: 'ticketing',
    strategy: { axisId: 'seat-hold', strategyId },
  });
  const all = [ticketing('no-lock'), makeRun('s', 's', '2026-12-26T12:00:00Z')];

  it('거른 결과를 받아도 전에 본 전략이 남는다', () => {
    const seen = addSeenStrategies(addSeenStrategies({}, all), [ticketing('redis-lock')]);

    expect(strategyOptions(seen, {}, 'ALL')).toEqual(['direct-db', 'no-lock', 'redis-lock']);
    expect(strategyOptions(seen, {}, 'ticketing')).toEqual(['no-lock', 'redis-lock']);
  });

  it('고른 시나리오의 manifest 전략을 합치고 다른 시나리오 것은 섞지 않는다', () => {
    const seen = addSeenStrategies({}, all);
    const manifests = { ticketing: ['no-lock', 'pessimistic-lock'], subscription: ['kafka'] };

    expect(strategyOptions(seen, manifests, 'ticketing')).toEqual(['no-lock', 'pessimistic-lock']);
    expect(strategyOptions(seen, manifests, 'delivery')).toEqual([]);
  });

  it('새로 본 전략이 없으면 같은 객체를 돌려준다', () => {
    const seen = addSeenStrategies({}, all);

    expect(addSeenStrategies(seen, all)).toBe(seen);
  });
});

describe('비교 선택', () => {
  const run = (runId: string, scenarioId = 'ticketing'): RunSummary => ({
    ...makeRun(runId, runId, '2026-12-26T12:00:00Z'),
    scenarioId,
  });

  it('지금 페이지에 없는 실험이 섞여도 다른 시나리오를 알아챈다', () => {
    expect(hasMixedScenarios([run('a'), run('b', 'subscription')])).toBe(true);
    expect(hasMixedScenarios([run('a'), run('b')])).toBe(false);
    expect(hasMixedScenarios([])).toBe(false);
  });

  it('다시 고르면 빠지고 네 개를 넘지 않는다', () => {
    const four = ['a', 'b', 'c', 'd'].map((id) => run(id));

    expect(toggleSelected(four, run('e'))).toEqual(four);
    expect(toggleSelected(four, run('b')).map((r) => r.runId)).toEqual(['a', 'c', 'd']);
    expect(toggleSelected([run('a')], run('b')).map((r) => r.runId)).toEqual(['a', 'b']);
  });
});

describe('페이지', () => {
  it('조건을 바꾸면 첫 페이지로 돌아가고 다른 조건은 남는다', () => {
    const query = { choice: { ...ALL, scenario: 'ticketing' }, page: 3 };

    expect(withChoice(query, { state: 'FAILED' })).toEqual({
      choice: { ...ALL, scenario: 'ticketing', state: 'FAILED' },
      page: 0,
    });
  });

  it('끝을 넘어 비어 있을 때만 마지막 페이지를 대신 읽는다', () => {
    const result = (total: number, items: RunSummary[] = []) => ({
      items,
      page: 2,
      size: 20,
      total,
    });

    expect(pageToReadInstead(2, result(21))).toBe(1);
    expect(pageToReadInstead(2, result(0))).toBe(0);
    expect(pageToReadInstead(0, result(0))).toBeUndefined();
    expect(pageToReadInstead(1, result(21))).toBeUndefined();
    expect(
      pageToReadInstead(2, result(41, [makeRun('r', 'b', '2026-12-26T12:00:00Z')])),
    ).toBeUndefined();
  });
});

describe('lastPageOf', () => {
  it.each([
    [0, 0],
    [1, 0],
    [20, 0],
    [21, 1],
    [41, 2],
  ])('%i건이면 마지막 페이지는 %i', (total, expected) => {
    expect(lastPageOf(total, 20)).toBe(expected);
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
