import { describe, expect, it } from 'vitest';
import manifestJson from '../../../platform/scenario-contract/src/main/openapi/examples/ticketing-manifest.json?raw';
import type { Manifest } from '../api/contract';
import {
  getLoadPresets,
  getLoadStart,
  getScenarioSettingPresets,
  LOAD_PRESETS,
  type LoadStart,
  manifestDefaults,
  matchesLoadPreset,
  matchesScenarioSettingPreset,
  resetsLoadOnScenarioChange,
  resolveLinkedSettings,
  switchLoadMode,
} from './runPresets';
import { validateCommonLoadSettings, validateScenarioSettings } from './runValidation';

describe('LOAD_PRESETS', () => {
  it('satisfies common load setting bounds for every preset', () => {
    for (const preset of LOAD_PRESETS) {
      const { values } = preset;
      expect(values.requestsPerSecond).toBeGreaterThanOrEqual(10);
      expect(values.requestsPerSecond).toBeLessThanOrEqual(2000);
      expect(values.virtualUsers).toBeGreaterThanOrEqual(10);
      expect(values.virtualUsers).toBeLessThanOrEqual(1000);
      expect(values.rampSeconds).toBeGreaterThanOrEqual(0);
      expect(values.rampSeconds).toBeLessThanOrEqual(60);
      expect(values.holdSeconds).toBeGreaterThanOrEqual(10);
      expect(values.holdSeconds).toBeLessThanOrEqual(180);
      expect(values.thinkTimeMillis).toBeGreaterThanOrEqual(0);
      expect(values.thinkTimeMillis).toBeLessThanOrEqual(5000);
      expect(values.repeat).toBeGreaterThanOrEqual(1);
      expect(values.repeat).toBeLessThanOrEqual(5);
    }
  });

  it('matchesLoadPreset returns true only on exact field match', () => {
    const standard = LOAD_PRESETS.find((preset) => preset.id === 'standard');
    expect(standard).toBeDefined();
    if (!standard) return;

    expect(matchesLoadPreset(standard, { ...standard.values })).toBe(true);
    expect(
      matchesLoadPreset(standard, {
        ...standard.values,
        requestsPerSecond: standard.values.requestsPerSecond + 1,
      }),
    ).toBe(false);
  });
});

// edge 이미지를 만들 때는 frontend 만 복사하고 타입 검사를 하므로 JSON 모듈이 아니라 문자열로 읽는다.
const ticketingManifest: Manifest = JSON.parse(manifestJson);
const ticketingDefaults = manifestDefaults(ticketingManifest);

/**
 * 5.1 서버 상한(ticketing-service 의 LoadLimitProperties 기본값). 화면은 이 숫자를 갖지 않으므로
 * 시작 값이 서버에서 거절되지 않는지 확인할 때만 여기서 쓴다.
 */
const TICKETING_LIMIT = { requestsPerSecond: 200, virtualUsers: 100, thinkTimeMillis: 1000 };
const MAX_HOLD_REQUESTS_PER_SECOND = 400;

function expectAcceptedByTicketing(start: Pick<LoadStart, 'values'> & Partial<LoadStart>) {
  const { values } = start;
  const settings = {
    ...ticketingDefaults,
    ...resolveLinkedSettings(start.settings ?? {}, ticketingDefaults),
  };
  const attempts = 1 + Number(settings.reselectLimit);

  expect(validateCommonLoadSettings({ ...values, shape: 'RAMP_HOLD' })).toEqual([]);
  for (const axis of ticketingManifest.axes) {
    for (const strategy of axis.strategies) {
      const visible = ticketingManifest.settings.filter(
        (item) => !item.appliesTo?.length || item.appliesTo.includes(strategy.id),
      );
      expect(validateScenarioSettings(visible, settings)).toEqual([]);
    }
  }
  expect(values.holdSeconds).toBeGreaterThan(Number(settings.holdSeconds));
  if (values.mode === 'FIXED_RATE') {
    expect(values.requestsPerSecond).toBeLessThanOrEqual(TICKETING_LIMIT.requestsPerSecond);
    expect(values.requestsPerSecond * attempts).toBeLessThanOrEqual(MAX_HOLD_REQUESTS_PER_SECOND);
  } else {
    expect(values.virtualUsers).toBeLessThanOrEqual(TICKETING_LIMIT.virtualUsers);
    expect(Number(settings.seatCount)).toBeLessThan(values.virtualUsers);
    expect(values.thinkTimeMillis).toBeGreaterThanOrEqual(TICKETING_LIMIT.thinkTimeMillis);
    expect((values.virtualUsers * attempts * 1000) / values.thinkTimeMillis).toBeLessThanOrEqual(
      MAX_HOLD_REQUESTS_PER_SECOND,
    );
  }
}

describe('ticketing load start values', () => {
  it('starts within the server limits in both load modes', () => {
    expectAcceptedByTicketing(getLoadStart('ticketing', 'FIXED_RATE'));
    expectAcceptedByTicketing(getLoadStart('ticketing', 'FIXED_USERS'));
  });

  it('offers only presets the server accepts', () => {
    const presets = getLoadPresets('ticketing');
    expect(presets.map((preset) => preset.name)).toEqual([
      '빠른 확인',
      '표준 비교',
      '한꺼번에 몰림',
    ]);
    for (const preset of presets) expectAcceptedByTicketing(preset);
  });

  it('does not match a preset when a setting it fills was changed', () => {
    const rush = getLoadPresets('ticketing').find((preset) => preset.id === 'rush');
    if (!rush) throw new Error('rush preset missing');

    expect(
      matchesLoadPreset(
        rush,
        rush.values,
        { ...ticketingDefaults, seatCount: 50 },
        ticketingDefaults,
      ),
    ).toBe(true);
    expect(matchesLoadPreset(rush, rush.values, ticketingDefaults, ticketingDefaults)).toBe(false);
  });
});

describe('load start values of the other scenarios', () => {
  it.each(['subscription', 'sample'])('keeps the current values for %s', (scenarioId) => {
    for (const mode of ['FIXED_RATE', 'FIXED_USERS'] as const) {
      expect(getLoadStart(scenarioId, mode)).toEqual({
        values: {
          mode,
          requestsPerSecond: 200,
          virtualUsers: 300,
          rampSeconds: 10,
          holdSeconds: 60,
          thinkTimeMillis: 0,
          repeat: 1,
        },
        settings: {},
      });
    }
    expect(getLoadPresets(scenarioId)).toBe(LOAD_PRESETS);
    expect(LOAD_PRESETS.map((preset) => preset.id)).toEqual([
      'smoke',
      'standard',
      'high-load',
      'extreme',
    ]);
  });
});

describe('resetsLoadOnScenarioChange', () => {
  it('resets only when entering or leaving ticketing', () => {
    expect(resetsLoadOnScenarioChange('ticketing', 'ticketing')).toBe(true);
    expect(resetsLoadOnScenarioChange('subscription', 'ticketing')).toBe(true);
    expect(resetsLoadOnScenarioChange('ticketing', 'subscription')).toBe(true);
    expect(resetsLoadOnScenarioChange('subscription', 'sample')).toBe(false);
  });
});

describe('switchLoadMode', () => {
  const start = (mode: 'FIXED_RATE' | 'FIXED_USERS') => ({
    values: getLoadStart('ticketing', mode).values,
    settings: {
      ...ticketingDefaults,
      ...resolveLinkedSettings(getLoadStart('ticketing', mode).settings, ticketingDefaults),
    },
  });

  it('moves untouched ticketing values to the start values of the new mode and back', () => {
    const users = switchLoadMode(
      'ticketing',
      start('FIXED_RATE'),
      'FIXED_USERS',
      ticketingDefaults,
    );
    expect(users).toEqual(start('FIXED_USERS'));
    expect(switchLoadMode('ticketing', users, 'FIXED_RATE', ticketingDefaults)).toEqual(
      start('FIXED_RATE'),
    );
  });

  it('keeps values the user changed', () => {
    const current = start('FIXED_RATE');
    const edited = {
      values: { ...current.values, virtualUsers: 150, holdSeconds: 90 },
      settings: { ...current.settings, seatCount: 120 },
    };
    const users = switchLoadMode('ticketing', edited, 'FIXED_USERS', ticketingDefaults);

    expect(users.values).toMatchObject({
      mode: 'FIXED_USERS',
      virtualUsers: 150,
      holdSeconds: 90,
      thinkTimeMillis: 1000,
    });
    expect(users.settings.seatCount).toBe(120);
  });

  it('turns every ticketing preset into an accepted load after a mode switch', () => {
    for (const preset of getLoadPresets('ticketing')) {
      const mode = preset.values.mode === 'FIXED_RATE' ? 'FIXED_USERS' : 'FIXED_RATE';
      expectAcceptedByTicketing(
        switchLoadMode(
          'ticketing',
          {
            values: preset.values,
            settings: {
              ...ticketingDefaults,
              ...resolveLinkedSettings(preset.settings ?? {}, ticketingDefaults),
            },
          },
          mode,
          ticketingDefaults,
        ),
      );
    }
  });

  it('changes only the mode in the other scenarios', () => {
    const current = {
      values: getLoadStart('subscription', 'FIXED_RATE').values,
      settings: { peakRps: 500 },
    };
    expect(switchLoadMode('subscription', current, 'FIXED_USERS', { peakRps: 500 })).toEqual({
      values: { ...current.values, mode: 'FIXED_USERS' },
      settings: { peakRps: 500 },
    });
  });
});

describe('SCENARIO_SETTING_PRESETS', () => {
  it('provides valid subscription presets', () => {
    const presets = getScenarioSettingPresets('subscription');
    expect(presets.length).toBeGreaterThan(0);

    for (const preset of presets) {
      const v = preset.values;
      expect(Number(v.totalShares)).toBeGreaterThanOrEqual(1);
      expect(Number(v.maxSharesPerUser)).toBeGreaterThanOrEqual(1);
      expect(Number(v.sharePrice)).toBeGreaterThanOrEqual(1);
      expect(Number(v.normalRps)).toBeGreaterThanOrEqual(1);
      expect(Number(v.peakRps)).toBeGreaterThanOrEqual(Number(v.normalRps));
      expect(Number(v.deadlineSeconds)).toBeGreaterThanOrEqual(5);
      expect(Number(v.surgeStartBeforeDeadlineSeconds)).toBeGreaterThanOrEqual(1);
      expect(Number(v.surgeStartBeforeDeadlineSeconds)).toBeLessThan(Number(v.deadlineSeconds));
      expect(Number(v.afterDeadlineSeconds)).toBeGreaterThanOrEqual(0);
      expect(Number(v.kafkaConsumerCount)).toBeGreaterThanOrEqual(1);
      expect(Number(v.kafkaBatchSize)).toBeGreaterThanOrEqual(1);
      expect(Number(v.inMemoryBatchSize)).toBeGreaterThanOrEqual(1);
      expect(Number(v.inMemoryFlushIntervalMillis)).toBeGreaterThanOrEqual(10);
      expect(Number(v.redisStreamBatchSize)).toBeGreaterThanOrEqual(1);
      expect(Number(v.allocationPartitions)).toBeGreaterThanOrEqual(1);
      expect(Number(v.postprocessTimeoutSeconds)).toBeGreaterThanOrEqual(1);
    }
  });

  it('returns empty array for unknown scenario', () => {
    expect(getScenarioSettingPresets('unknown')).toEqual([]);
  });

  it('matchesScenarioSettingPreset checks only visible keys and handles empty overlap', () => {
    const [quickVerify] = getScenarioSettingPresets('subscription');
    expect(quickVerify).toBeDefined();
    if (!quickVerify) return;

    const visibleIds = ['totalShares', 'normalRps', 'peakRps'];
    expect(
      matchesScenarioSettingPreset(
        quickVerify,
        {
          ...quickVerify.values,
          kafkaConsumerCount: 999,
        },
        visibleIds,
      ),
    ).toBe(true);

    expect(
      matchesScenarioSettingPreset(
        quickVerify,
        {
          ...quickVerify.values,
          peakRps: 999,
        },
        visibleIds,
      ),
    ).toBe(false);

    expect(matchesScenarioSettingPreset(quickVerify, quickVerify.values, ['nonExistent'])).toBe(
      false,
    );
  });
});
