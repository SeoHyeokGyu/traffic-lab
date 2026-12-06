import type { components, Problem } from './contract';

export type FieldError = components['schemas']['FieldError'];

/** RFC 9457 Problem Details 오류를 감싸는 API 예외 클래스 */
export class ApiProblemError extends Error {
  readonly problem: Problem;
  readonly status: number;
  readonly title: string;
  readonly detail?: string;
  readonly type?: string;
  readonly instance?: string;
  readonly errors?: FieldError[];

  constructor(problem: Problem) {
    super(problem.detail ?? problem.title);
    this.name = 'ApiProblemError';
    this.problem = problem;
    this.status = problem.status;
    this.title = problem.title;
    this.detail = problem.detail;
    this.type = problem.type;
    this.instance = problem.instance;
    this.errors = problem.errors;
  }
}

function isFieldError(value: unknown): value is FieldError {
  if (typeof value !== 'object' || value === null) return false;
  const candidate = value as Record<string, unknown>;
  return typeof candidate.field === 'string' && typeof candidate.message === 'string';
}

function parseProblemObject(raw: unknown, fallbackStatus: number, fallbackTitle: string): Problem {
  if (typeof raw !== 'object' || raw === null || Array.isArray(raw)) {
    return { status: fallbackStatus, title: fallbackTitle };
  }

  const record = raw as Record<string, unknown>;
  const status = typeof record.status === 'number' ? record.status : fallbackStatus;
  const title =
    typeof record.title === 'string' && record.title.trim().length > 0
      ? record.title
      : fallbackTitle;
  const detail = typeof record.detail === 'string' ? record.detail : undefined;
  const type = typeof record.type === 'string' ? record.type : undefined;
  const instance = typeof record.instance === 'string' ? record.instance : undefined;
  const errors = Array.isArray(record.errors) ? record.errors.filter(isFieldError) : undefined;

  return {
    status,
    title,
    ...(detail !== undefined ? { detail } : {}),
    ...(type !== undefined ? { type } : {}),
    ...(instance !== undefined ? { instance } : {}),
    ...(errors !== undefined ? { errors } : {}),
  };
}

/** HTTP 실패 응답을 RFC 9457 Problem 기반 ApiProblemError로 파싱한다. */
export async function parseProblemResponse(response: Response): Promise<ApiProblemError> {
  const fallbackTitle = response.statusText || `HTTP ${response.status}`;

  let text = '';
  try {
    text = await response.text();
  } catch {
    return new ApiProblemError({ status: response.status, title: fallbackTitle });
  }

  const trimmed = text.trim();
  if (!trimmed) {
    return new ApiProblemError({ status: response.status, title: fallbackTitle });
  }

  try {
    const parsed: unknown = JSON.parse(trimmed);
    const problem = parseProblemObject(parsed, response.status, fallbackTitle);
    return new ApiProblemError(problem);
  } catch {
    return new ApiProblemError({
      status: response.status,
      title: fallbackTitle,
      detail: trimmed,
    });
  }
}

/** Problem.errors 목록을 필드명 → 오류 메시지 맵으로 변환한다. */
export function mapFieldErrors(problem: Problem): Record<string, string> {
  const mapped: Record<string, string> = {};
  if (!problem.errors) return mapped;

  for (const err of problem.errors) {
    if (!(err.field in mapped)) {
      mapped[err.field] = err.message;
    }
  }
  return mapped;
}

/** 401(미인증) 또는 403(권한 부족) API 오류인지 판별한다. */
export function isAuthError(err: unknown): boolean {
  return err instanceof ApiProblemError && (err.status === 401 || err.status === 403);
}
