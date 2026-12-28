import { describe, expect, it } from 'vitest';
import {
  getScenarioSettingPresets,
  LOAD_PRESETS,
  matchesLoadPreset,
  matchesScenarioSettingPreset,
} from './runPresets';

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
