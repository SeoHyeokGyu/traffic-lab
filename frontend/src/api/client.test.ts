import { afterEach, describe, expect, it, vi } from 'vitest';
import { apiClient } from './client';
import type { CreateRunsRequest } from './contract';
import { ApiProblemError } from './errors';

const request: CreateRunsRequest = {
  scenarioId: 'ticketing',
  repeat: 1,
  run: {
    manifestVersion: '2026-12-05.2',
    strategy: { axisId: 'seat-hold', strategyId: 'no-lock' },
    settings: {},
    load: {
      mode: 'FIXED_RATE',
      shape: 'RAMP_HOLD',
      virtualUsers: 300,
      rampSeconds: 10,
      holdSeconds: 60,
      thinkTimeMillis: 0,
    },
  },
  faults: [],
};

afterEach(() => vi.unstubAllGlobals());

describe('apiClient.listRuns', () => {
  async function requestedUrl(call: () => Promise<unknown>): Promise<string> {
    const urls: string[] = [];
    vi.stubGlobal('fetch', async (url: string) => {
      urls.push(url);
      return Response.json({ items: [], page: 0, size: 20, total: 0 });
    });
    await call();
    return urls.join();
  }

  it('sends only the page without a filter', async () => {
    expect(await requestedUrl(() => apiClient.listRuns())).toBe('/api/runs?page=0');
  });

  it('sends the given filters and encodes them', async () => {
    const url = await requestedUrl(() =>
      apiClient.listRuns(2, {
        scenario: 'a&b',
        status: 'FAILED',
        strategy: undefined,
        from: '2026-12-19T15:00:00.000Z',
      }),
    );

    expect(url).toBe(
      '/api/runs?page=2&scenario=a%26b&status=FAILED&from=2026-12-19T15%3A00%3A00.000Z',
    );
  });
});

describe('apiClient.createRuns', () => {
  it('keeps detail and field errors of a 400 problem response', async () => {
    const errors = [{ field: 'load.holdSeconds', message: '180 이하여야 합니다: 181' }];
    vi.stubGlobal('fetch', async () =>
      Response.json(
        { title: 'Bad Request', status: 400, detail: 'load.holdSeconds: 180 이하', errors },
        { status: 400, headers: { 'Content-Type': 'application/problem+json' } },
      ),
    );

    const failure = await apiClient.createRuns(request).catch((err: unknown) => err);

    expect(failure).toBeInstanceOf(ApiProblemError);
    expect(failure).toMatchObject({ status: 400, detail: 'load.holdSeconds: 180 이하', errors });
  });

  it('does not expose an HTML error page from the proxy', async () => {
    vi.stubGlobal(
      'fetch',
      async () =>
        new Response('<html>nginx</html>', {
          status: 502,
          headers: { 'Content-Type': 'text/html' },
        }),
    );

    await expect(apiClient.createRuns(request)).rejects.toThrow('API 오류 (502): /api/runs');
  });

  it('keeps status and url when a JSON error carries no reason', async () => {
    vi.stubGlobal('fetch', async () =>
      Response.json({ status: 500, error: 'Internal Server Error' }, { status: 500 }),
    );

    await expect(apiClient.createRuns(request)).rejects.toThrow('API 오류 (500): /api/runs');
  });

  it('returns the created batch on success', async () => {
    const batch = { batchId: 'b', runs: [] };
    vi.stubGlobal('fetch', async () => Response.json(batch, { status: 201 }));

    await expect(apiClient.createRuns(request)).resolves.toEqual(batch);
  });
});
