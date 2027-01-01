import { describe, expect, it } from 'vitest';
import { getMockRunPage, getMockRuns } from './mock';

describe('getMockRunPage', () => {
  it('서버처럼 최신순으로 주고 total 은 거른 뒤의 수다', () => {
    const page = getMockRunPage(0, { scenario: 'ticketing', status: 'COMPLETED' });
    const times = getMockRunPage(0).items.map((run) => Date.parse(run.createdAt));

    expect(page.items.map((run) => run.strategy.strategyId)).toEqual(['no-lock']);
    expect(page.total).toBe(1);
    expect(times).toEqual([...times].sort((a, b) => b - a));
  });

  it('from 은 포함하고 to 는 뺀다', () => {
    const oldest = '2026-12-06T04:40:00Z';
    const next = '2026-12-06T05:50:00Z';

    expect(getMockRunPage(0, { from: oldest, to: next }).items.map((r) => r.createdAt)).toEqual([
      oldest,
    ]);
  });

  it('범위를 넘은 페이지는 비고 total 은 남는다', () => {
    expect(getMockRunPage(1)).toMatchObject({ items: [], page: 1, total: getMockRuns().length });
  });
});
