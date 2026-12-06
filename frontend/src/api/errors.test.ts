import { describe, expect, it } from 'vitest';
import type { Problem } from './contract';
import { ApiProblemError, isAuthError, mapFieldErrors, parseProblemResponse } from './errors';

describe('ApiProblemError', () => {
  it('wraps Problem fields and prefers detail as Error message', () => {
    const problem: Problem = {
      type: 'https://traffic-lab.dev/problems/validation',
      title: 'Validation Failed',
      status: 400,
      detail: '입력값이 허용 범위를 벗어났습니다.',
      instance: '/api/runs',
      errors: [{ field: 'holdSeconds', message: '10~180초 범위여야 합니다.' }],
    };

    const err = new ApiProblemError(problem);

    expect(err).toBeInstanceOf(Error);
    expect(err).toBeInstanceOf(ApiProblemError);
    expect(err.name).toBe('ApiProblemError');
    expect(err.message).toBe('입력값이 허용 범위를 벗어났습니다.');
    expect(err.status).toBe(400);
    expect(err.title).toBe('Validation Failed');
    expect(err.detail).toBe('입력값이 허용 범위를 벗어났습니다.');
    expect(err.type).toBe('https://traffic-lab.dev/problems/validation');
    expect(err.instance).toBe('/api/runs');
    expect(err.errors).toEqual([{ field: 'holdSeconds', message: '10~180초 범위여야 합니다.' }]);
    expect(err.problem).toBe(problem);
  });

  it('falls back to title as Error message when detail is omitted', () => {
    const err = new ApiProblemError({ status: 404, title: 'Run Not Found' });
    expect(err.message).toBe('Run Not Found');
    expect(err.detail).toBeUndefined();
    expect(err.errors).toBeUndefined();
  });
});

describe('mapFieldErrors', () => {
  it('returns an empty object when problem has no errors', () => {
    expect(mapFieldErrors({ status: 400, title: 'Bad Request' })).toEqual({});
    expect(mapFieldErrors({ status: 400, title: 'Bad Request', errors: [] })).toEqual({});
  });

  it('maps each FieldError by field name and keeps the first error for duplicate fields', () => {
    const problem: Problem = {
      status: 400,
      title: 'Validation Failed',
      errors: [
        { field: 'virtualUsers', message: '10~1000명 범위여야 합니다.' },
        { field: 'holdSeconds', message: '10~180초 범위여야 합니다.' },
        { field: 'virtualUsers', message: '중복 오류는 무시됩니다.' },
      ],
    };

    expect(mapFieldErrors(problem)).toEqual({
      virtualUsers: '10~1000명 범위여야 합니다.',
      holdSeconds: '10~180초 범위여야 합니다.',
    });
  });
});

describe('isAuthError', () => {
  it('returns true for 401 and 403 ApiProblemError', () => {
    expect(isAuthError(new ApiProblemError({ status: 401, title: 'Unauthorized' }))).toBe(true);
    expect(isAuthError(new ApiProblemError({ status: 403, title: 'Forbidden' }))).toBe(true);
  });

  it('returns false for other HTTP statuses and non-ApiProblemError values', () => {
    expect(isAuthError(new ApiProblemError({ status: 400, title: 'Bad Request' }))).toBe(false);
    expect(isAuthError(new ApiProblemError({ status: 404, title: 'Not Found' }))).toBe(false);
    expect(isAuthError(new ApiProblemError({ status: 500, title: 'Internal Error' }))).toBe(false);
    expect(isAuthError(new Error('Unauthorized'))).toBe(false);
    expect(isAuthError({ status: 401 })).toBe(false);
    expect(isAuthError(null)).toBe(false);
  });
});

describe('parseProblemResponse', () => {
  it('parses an RFC 9457 application/problem+json response with field errors', async () => {
    const body: Problem = {
      type: 'https://traffic-lab.dev/problems/invalid-settings',
      title: 'Invalid Run Settings',
      status: 400,
      detail: '부하 설정 검증에 실패했습니다.',
      errors: [{ field: 'load.holdSeconds', message: '지속 시간이 너무 깁니다.' }],
    };
    const response = new Response(JSON.stringify(body), {
      status: 400,
      statusText: 'Bad Request',
      headers: { 'Content-Type': 'application/problem+json' },
    });

    const err = await parseProblemResponse(response);

    expect(err).toBeInstanceOf(ApiProblemError);
    expect(err.status).toBe(400);
    expect(err.title).toBe('Invalid Run Settings');
    expect(err.detail).toBe('부하 설정 검증에 실패했습니다.');
    expect(err.errors).toEqual([
      { field: 'load.holdSeconds', message: '지속 시간이 너무 깁니다.' },
    ]);
  });

  it('fills missing status and title from Response metadata for partial JSON payloads', async () => {
    const response = new Response(JSON.stringify({ detail: '세션이 만료되었습니다.' }), {
      status: 401,
      statusText: 'Unauthorized',
      headers: { 'Content-Type': 'application/json' },
    });

    const err = await parseProblemResponse(response);

    expect(err.status).toBe(401);
    expect(err.title).toBe('Unauthorized');
    expect(err.detail).toBe('세션이 만료되었습니다.');
    expect(isAuthError(err)).toBe(true);
  });

  it('handles plain text error responses gracefully', async () => {
    const response = new Response('Service Unavailable', {
      status: 503,
      statusText: 'Service Unavailable',
      headers: { 'Content-Type': 'text/plain' },
    });

    const err = await parseProblemResponse(response);

    expect(err.status).toBe(503);
    expect(err.title).toBe('Service Unavailable');
    expect(err.detail).toBe('Service Unavailable');
  });

  it('handles empty error bodies using HTTP status fallback', async () => {
    const response = new Response(null, { status: 500 });

    const err = await parseProblemResponse(response);

    expect(err.status).toBe(500);
    expect(err.title).toBe('HTTP 500');
    expect(err.detail).toBeUndefined();
  });
});
