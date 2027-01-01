import { describe, expect, it } from 'vitest';
import {
  COMMON_LIMITS,
  type CommonLoadValidationInput,
  calculateEstimatedTotalRequests,
  calculateMaxBatchDurationSeconds,
  validateCommonLoadSettings,
  validateScenarioSettings,
} from './runValidation';

function makeValidInput(
  overrides: Partial<CommonLoadValidationInput> = {},
): CommonLoadValidationInput {
  return {
    mode: 'FIXED_RATE',
    shape: 'RAMP_HOLD',
    requestsPerSecond: 200,
    virtualUsers: 300,
    rampSeconds: 10,
    holdSeconds: 60,
    thinkTimeMillis: 0,
    repeat: 1,
    ...overrides,
  };
}

describe('validateCommonLoadSettings', () => {
  it('accepts valid FIXED_RATE + RAMP_HOLD settings', () => {
    expect(validateCommonLoadSettings(makeValidInput())).toEqual([]);
  });

  it('accepts valid FIXED_RATE + DEADLINE_SURGE settings', () => {
    expect(validateCommonLoadSettings(makeValidInput({ shape: 'DEADLINE_SURGE' }))).toEqual([]);
  });

  it('accepts valid FIXED_USERS + RAMP_HOLD settings without requestsPerSecond', () => {
    expect(
      validateCommonLoadSettings(
        makeValidInput({
          mode: 'FIXED_USERS',
          shape: 'RAMP_HOLD',
          requestsPerSecond: undefined,
        }),
      ),
    ).toEqual([]);
  });

  it('accepts exact boundary min and max limits', () => {
    expect(
      validateCommonLoadSettings({
        mode: 'FIXED_RATE',
        shape: 'RAMP_HOLD',
        requestsPerSecond: COMMON_LIMITS.requestsPerSecond.min,
        virtualUsers: COMMON_LIMITS.virtualUsers.min,
        rampSeconds: COMMON_LIMITS.rampSeconds.min,
        holdSeconds: COMMON_LIMITS.holdSeconds.min,
        thinkTimeMillis: COMMON_LIMITS.thinkTimeMillis.min,
        repeat: COMMON_LIMITS.repeat.min,
      }),
    ).toEqual([]);

    expect(
      validateCommonLoadSettings({
        mode: 'FIXED_RATE',
        shape: 'DEADLINE_SURGE',
        requestsPerSecond: COMMON_LIMITS.requestsPerSecond.max,
        virtualUsers: COMMON_LIMITS.virtualUsers.max,
        rampSeconds: COMMON_LIMITS.rampSeconds.max,
        holdSeconds: COMMON_LIMITS.holdSeconds.max,
        thinkTimeMillis: COMMON_LIMITS.thinkTimeMillis.max,
        repeat: COMMON_LIMITS.repeat.max,
      }),
    ).toEqual([]);
  });

  it('rejects FIXED_USERS combined with DEADLINE_SURGE', () => {
    const errors = validateCommonLoadSettings(
      makeValidInput({
        mode: 'FIXED_USERS',
        shape: 'DEADLINE_SURGE',
        requestsPerSecond: undefined,
      }),
    );

    expect(errors).toHaveLength(1);
    expect(errors[0]?.field).toBe('shape');
  });

  it('rejects missing or out-of-range requestsPerSecond in FIXED_RATE mode', () => {
    expect(
      validateCommonLoadSettings(makeValidInput({ requestsPerSecond: undefined })).map(
        (e) => e.field,
      ),
    ).toEqual(['requestsPerSecond']);

    expect(
      validateCommonLoadSettings(
        makeValidInput({ requestsPerSecond: COMMON_LIMITS.requestsPerSecond.min - 1 }),
      ).map((e) => e.field),
    ).toEqual(['requestsPerSecond']);

    expect(
      validateCommonLoadSettings(
        makeValidInput({ requestsPerSecond: COMMON_LIMITS.requestsPerSecond.max + 1 }),
      ).map((e) => e.field),
    ).toEqual(['requestsPerSecond']);
  });

  it('rejects out-of-range virtualUsers, rampSeconds, holdSeconds, thinkTimeMillis, and repeat', () => {
    const errors = validateCommonLoadSettings({
      mode: 'FIXED_RATE',
      shape: 'RAMP_HOLD',
      requestsPerSecond: 200,
      virtualUsers: COMMON_LIMITS.virtualUsers.max + 1,
      rampSeconds: -1,
      holdSeconds: COMMON_LIMITS.holdSeconds.min - 1,
      thinkTimeMillis: COMMON_LIMITS.thinkTimeMillis.max + 1,
      repeat: COMMON_LIMITS.repeat.max + 1,
    });

    expect(errors.map((e) => e.field)).toEqual([
      'virtualUsers',
      'rampSeconds',
      'load.holdSeconds',
      'thinkTimeMillis',
      'repeat',
    ]);
  });

  it('rejects NaN and non-integer repeat values', () => {
    const errors = validateCommonLoadSettings(
      makeValidInput({
        requestsPerSecond: Number.NaN,
        repeat: 2.5,
      }),
    );

    expect(errors.map((e) => e.field)).toEqual(['requestsPerSecond', 'repeat']);
  });
});

describe('validateScenarioSettings', () => {
  const optional = { id: 'dbPoolSize', name: '풀 크기', type: 'INTEGER', minimum: 1 } as const;
  const required = {
    ...optional,
    id: 'seatCount',
    name: '좌석 수',
    defaultValue: 500,
    maximum: 2000,
  };

  it('accepts an empty value only when the manifest has no default', () => {
    expect(validateScenarioSettings([optional, { ...optional, defaultValue: null }], {})).toEqual(
      [],
    );
    expect(validateScenarioSettings([required], {}).map((e) => e.field)).toEqual(['seatCount']);
  });

  it('checks the range of values that were entered', () => {
    expect(
      validateScenarioSettings([optional, required], { dbPoolSize: 0, seatCount: 2001 }).map(
        (e) => e.field,
      ),
    ).toEqual(['dbPoolSize', 'seatCount']);
  });
});

describe('calculateEstimatedTotalRequests', () => {
  it('calculates ramp triangle + hold rectangle multiplied by repeat in FIXED_RATE mode', () => {
    expect(
      calculateEstimatedTotalRequests({
        mode: 'FIXED_RATE',
        requestsPerSecond: 200,
        rampSeconds: 10,
        holdSeconds: 60,
        repeat: 1,
      }),
    ).toBe(13000);

    expect(
      calculateEstimatedTotalRequests({
        mode: 'FIXED_RATE',
        requestsPerSecond: 200,
        rampSeconds: 10,
        holdSeconds: 60,
        repeat: 3,
      }),
    ).toBe(39000);
  });

  it('handles zero rampSeconds in FIXED_RATE mode', () => {
    expect(
      calculateEstimatedTotalRequests({
        mode: 'FIXED_RATE',
        requestsPerSecond: 100,
        rampSeconds: 0,
        holdSeconds: 30,
        repeat: 2,
      }),
    ).toBe(6000);
  });

  it('returns null in FIXED_USERS mode', () => {
    expect(
      calculateEstimatedTotalRequests({
        mode: 'FIXED_USERS',
        requestsPerSecond: 200,
        rampSeconds: 10,
        holdSeconds: 60,
        repeat: 1,
      }),
    ).toBeNull();
  });

  it('returns null when requestsPerSecond is undefined or non-finite', () => {
    expect(
      calculateEstimatedTotalRequests({
        mode: 'FIXED_RATE',
        requestsPerSecond: undefined,
        rampSeconds: 10,
        holdSeconds: 60,
        repeat: 1,
      }),
    ).toBeNull();

    expect(
      calculateEstimatedTotalRequests({
        mode: 'FIXED_RATE',
        requestsPerSecond: Number.NaN,
        rampSeconds: 10,
        holdSeconds: 60,
        repeat: 1,
      }),
    ).toBeNull();
  });
});

describe('calculateMaxBatchDurationSeconds', () => {
  it('computes (rampSeconds + holdSeconds) * repeat', () => {
    expect(calculateMaxBatchDurationSeconds(10, 60, 1)).toBe(70);
    expect(calculateMaxBatchDurationSeconds(10, 60, 3)).toBe(210);
    expect(calculateMaxBatchDurationSeconds(0, 30, 5)).toBe(150);
  });
});
