import type { components } from '../api/contract';

export type FieldError = components['schemas']['FieldError'];
export type LoadMode = components['schemas']['LoadMode'];
export type LoadShape = components['schemas']['LoadShape'];
type SettingDefinition = components['schemas']['SettingDefinition'];

/** 공통 부하 설정 허용 범위 (기능 명세 §4.1, 기준 측정 전 보수적 상한 적용) */
export const COMMON_LIMITS = {
  requestsPerSecond: { min: 10, max: 2000 },
  virtualUsers: { min: 10, max: 1000 },
  rampSeconds: { min: 0, max: 60 },
  holdSeconds: { min: 10, max: 180 },
  thinkTimeMillis: { min: 0, max: 5000 },
  repeat: { min: 1, max: 5 },
} as const;

export interface CommonLoadValidationInput {
  mode: LoadMode;
  shape: LoadShape;
  requestsPerSecond?: number;
  virtualUsers: number;
  rampSeconds: number;
  holdSeconds: number;
  thinkTimeMillis: number;
  repeat: number;
}

export type EstimatedRequestsInput = Pick<
  CommonLoadValidationInput,
  'mode' | 'requestsPerSecond' | 'rampSeconds' | 'holdSeconds' | 'repeat'
>;

function isInRange(value: number, min: number, max: number): boolean {
  return Number.isFinite(value) && value >= min && value <= max;
}

/** 공통 부하 설정을 검증하고 필드별 오류 목록을 반환한다 (§4.1). */
export function validateCommonLoadSettings(input: CommonLoadValidationInput): FieldError[] {
  const errors: FieldError[] = [];

  if (input.mode === 'FIXED_RATE') {
    if (
      input.requestsPerSecond === undefined ||
      !isInRange(
        input.requestsPerSecond,
        COMMON_LIMITS.requestsPerSecond.min,
        COMMON_LIMITS.requestsPerSecond.max,
      )
    ) {
      errors.push({
        field: 'requestsPerSecond',
        message: `초당 요청 수는 ${COMMON_LIMITS.requestsPerSecond.min}~${COMMON_LIMITS.requestsPerSecond.max} 범위여야 합니다.`,
      });
    }
  }

  if (input.mode === 'FIXED_USERS' && input.shape === 'DEADLINE_SURGE') {
    errors.push({
      field: 'shape',
      message: '마감 몰림 모양은 초당 요청 수 고정 방식에서만 선택할 수 있습니다.',
    });
  }

  if (
    !isInRange(input.virtualUsers, COMMON_LIMITS.virtualUsers.min, COMMON_LIMITS.virtualUsers.max)
  ) {
    errors.push({
      field: 'virtualUsers',
      message: `가상 사용자 수는 ${COMMON_LIMITS.virtualUsers.min}~${COMMON_LIMITS.virtualUsers.max}명 범위여야 합니다.`,
    });
  }

  if (!isInRange(input.rampSeconds, COMMON_LIMITS.rampSeconds.min, COMMON_LIMITS.rampSeconds.max)) {
    errors.push({
      field: 'rampSeconds',
      message: `증가 시간은 ${COMMON_LIMITS.rampSeconds.min}~${COMMON_LIMITS.rampSeconds.max}초 범위여야 합니다.`,
    });
  }

  if (!isInRange(input.holdSeconds, COMMON_LIMITS.holdSeconds.min, COMMON_LIMITS.holdSeconds.max)) {
    errors.push({
      // 5.1 의 점유 유지 시간도 id 가 holdSeconds 라서 서버처럼 구분한다.
      field: 'load.holdSeconds',
      message: `지속 시간은 ${COMMON_LIMITS.holdSeconds.min}~${COMMON_LIMITS.holdSeconds.max}초 범위여야 합니다.`,
    });
  }

  if (
    !isInRange(
      input.thinkTimeMillis,
      COMMON_LIMITS.thinkTimeMillis.min,
      COMMON_LIMITS.thinkTimeMillis.max,
    )
  ) {
    errors.push({
      field: 'thinkTimeMillis',
      message: `요청 간격은 ${COMMON_LIMITS.thinkTimeMillis.min}~${COMMON_LIMITS.thinkTimeMillis.max}ms 범위여야 합니다.`,
    });
  }

  if (
    !Number.isInteger(input.repeat) ||
    !isInRange(input.repeat, COMMON_LIMITS.repeat.min, COMMON_LIMITS.repeat.max)
  ) {
    errors.push({
      field: 'repeat',
      message: `반복 횟수는 ${COMMON_LIMITS.repeat.min}~${COMMON_LIMITS.repeat.max}회 범위여야 합니다.`,
    });
  }

  return errors;
}

/** 기본값이 없는 항목은 비워 둘 수 있다. 그때는 서비스가 정한 값으로 실행한다. */
export function isOptionalSetting(item: SettingDefinition): boolean {
  return item.defaultValue === undefined || item.defaultValue === null;
}

/** manifest 가 정한 시나리오 설정의 범위를 검증한다. */
export function validateScenarioSettings(
  items: readonly SettingDefinition[],
  values: Readonly<Record<string, string | number>>,
): FieldError[] {
  const errors: FieldError[] = [];
  for (const item of items) {
    if (item.type !== 'INTEGER' && item.type !== 'NUMBER') continue;
    if (values[item.id] === undefined && isOptionalSetting(item)) continue;

    const value = Number(values[item.id]);
    if (Number.isNaN(value)) {
      errors.push({ field: item.id, message: `${item.name} 값을 입력해 주세요.` });
      continue;
    }
    if (item.minimum != null && value < item.minimum) {
      errors.push({
        field: item.id,
        message: `${item.name}은(는) ${item.minimum}${item.unit ?? ''} 이상이어야 합니다.`,
      });
    }
    if (item.maximum != null && value > item.maximum) {
      errors.push({
        field: item.id,
        message: `${item.name}은(는) ${item.maximum}${item.unit ?? ''} 이하여야 합니다.`,
      });
    }
  }
  return errors;
}

/**
 * 예상 총 요청 수를 계산한다 (§4.1).
 * 초당 요청 수 고정(FIXED_RATE)에서만 계산 가능하며, 가상 사용자 수 고정(FIXED_USERS)에서는 null을 반환한다.
 */
export function calculateEstimatedTotalRequests(input: EstimatedRequestsInput): number | null {
  if (input.mode !== 'FIXED_RATE') return null;
  if (input.requestsPerSecond === undefined || !Number.isFinite(input.requestsPerSecond)) {
    return null;
  }
  if (
    !Number.isFinite(input.rampSeconds) ||
    !Number.isFinite(input.holdSeconds) ||
    !Number.isFinite(input.repeat) ||
    input.requestsPerSecond < 0 ||
    input.rampSeconds < 0 ||
    input.holdSeconds < 0 ||
    input.repeat < 0
  ) {
    return null;
  }

  const perRun = Math.round(
    input.rampSeconds * input.requestsPerSecond * 0.5 + input.holdSeconds * input.requestsPerSecond,
  );
  return perRun * input.repeat;
}

/** 반복 묶음의 최대 소요 시간(초)을 계산한다. */
export function calculateMaxBatchDurationSeconds(
  rampSeconds: number,
  holdSeconds: number,
  repeat: number,
): number {
  return (rampSeconds + holdSeconds) * repeat;
}
