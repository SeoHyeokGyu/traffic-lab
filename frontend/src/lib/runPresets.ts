import type { Manifest } from '../api/contract';

export type LoadMode = 'FIXED_RATE' | 'FIXED_USERS';

export interface LoadPresetValues {
  mode: LoadMode;
  requestsPerSecond: number;
  virtualUsers: number;
  rampSeconds: number;
  holdSeconds: number;
  thinkTimeMillis: number;
  repeat: number;
}

export type ScenarioSettingValues = Record<string, string | number>;

/** 부하 값과 함께 맞춰야 하는 시나리오 설정. null 은 manifest 기본값이다. */
export type LinkedSettings = Readonly<Record<string, string | number | null>>;

export interface LoadStart {
  values: LoadPresetValues;
  settings: LinkedSettings;
}

export interface LoadPreset {
  id: string;
  name: string;
  description: string;
  values: LoadPresetValues;
  settings?: LinkedSettings;
}

export interface ScenarioSettingPreset {
  id: string;
  name: string;
  description: string;
  values: Record<string, string | number>;
}

export const LOAD_PRESETS: readonly LoadPreset[] = [
  {
    id: 'smoke',
    name: '빠른 확인',
    description: '100 RPS · VU 100 · 5s+20s',
    values: {
      mode: 'FIXED_RATE',
      requestsPerSecond: 100,
      virtualUsers: 100,
      rampSeconds: 5,
      holdSeconds: 20,
      thinkTimeMillis: 0,
      repeat: 1,
    },
  },
  {
    id: 'standard',
    name: '표준 비교',
    description: '300 RPS · VU 300 · 10s+60s',
    values: {
      mode: 'FIXED_RATE',
      requestsPerSecond: 300,
      virtualUsers: 300,
      rampSeconds: 10,
      holdSeconds: 60,
      thinkTimeMillis: 0,
      repeat: 1,
    },
  },
  {
    id: 'high-load',
    name: '고부하 스트레스',
    description: '1,000 RPS · VU 500 · 15s+60s',
    values: {
      mode: 'FIXED_RATE',
      requestsPerSecond: 1000,
      virtualUsers: 500,
      rampSeconds: 15,
      holdSeconds: 60,
      thinkTimeMillis: 0,
      repeat: 1,
    },
  },
  {
    id: 'extreme',
    name: '극한 폭주',
    description: '2,000 RPS · VU 800 · 10s+60s',
    values: {
      mode: 'FIXED_RATE',
      requestsPerSecond: 2000,
      virtualUsers: 800,
      rampSeconds: 10,
      holdSeconds: 60,
      thinkTimeMillis: 0,
      repeat: 1,
    },
  },
];

const DEFAULT_LOAD_VALUES: Omit<LoadPresetValues, 'mode'> = {
  requestsPerSecond: 200,
  virtualUsers: 300,
  rampSeconds: 10,
  holdSeconds: 60,
  thinkTimeMillis: 0,
  repeat: 1,
};

const TICKETING = 'ticketing';

/**
 * 5.1 은 서버가 한 실험의 부하를 따로 제한한다. 상한은 서버만 알고, 여기에는 상한 안에서 시작하는 값만 둔다.
 * 인원 고정에서는 좌석이 인원보다 적어야 해 좌석 수도 함께 바꾼다.
 */
const TICKETING_LOAD_START: Readonly<Record<LoadMode, LoadStart>> = {
  FIXED_RATE: {
    values: { ...DEFAULT_LOAD_VALUES, mode: 'FIXED_RATE', requestsPerSecond: 100 },
    settings: { seatCount: null },
  },
  FIXED_USERS: {
    values: {
      ...DEFAULT_LOAD_VALUES,
      mode: 'FIXED_USERS',
      requestsPerSecond: 100,
      virtualUsers: 100,
      thinkTimeMillis: 1000,
    },
    settings: { seatCount: 50 },
  },
};

const TICKETING_LOAD_PRESETS: readonly LoadPreset[] = [
  {
    id: 'smoke',
    name: '빠른 확인',
    description: '초당 50명 · 5s+30s',
    values: {
      ...TICKETING_LOAD_START.FIXED_RATE.values,
      requestsPerSecond: 50,
      rampSeconds: 5,
      holdSeconds: 30,
    },
    settings: TICKETING_LOAD_START.FIXED_RATE.settings,
  },
  {
    id: 'standard',
    name: '표준 비교',
    description: '초당 100명 · 10s+60s',
    ...TICKETING_LOAD_START.FIXED_RATE,
  },
  {
    id: 'rush',
    name: '한꺼번에 몰림',
    description: '100명 고정 · 간격 1초 · 좌석 50 · 0s+60s',
    values: { ...TICKETING_LOAD_START.FIXED_USERS.values, rampSeconds: 0 },
    settings: TICKETING_LOAD_START.FIXED_USERS.settings,
  },
];

export function getLoadStart(scenarioId: string, mode: LoadMode): LoadStart {
  if (scenarioId === TICKETING) return TICKETING_LOAD_START[mode];
  return { values: { ...DEFAULT_LOAD_VALUES, mode }, settings: {} };
}

export function getLoadPresets(scenarioId: string): readonly LoadPreset[] {
  return scenarioId === TICKETING ? TICKETING_LOAD_PRESETS : LOAD_PRESETS;
}

/** 5.1 의 시작 값은 다른 시나리오와 달라서 들어가거나 나올 때만 부하 값을 되돌린다. */
export function resetsLoadOnScenarioChange(previous: string, next: string): boolean {
  return previous === TICKETING || next === TICKETING;
}

export function manifestDefaults(manifest: Manifest): ScenarioSettingValues {
  const defaults: ScenarioSettingValues = {};
  for (const item of manifest.settings) {
    if (typeof item.defaultValue === 'number' || typeof item.defaultValue === 'string') {
      defaults[item.id] = item.defaultValue;
    }
  }
  return defaults;
}

export function resolveLinkedSettings(
  settings: LinkedSettings,
  defaults: ScenarioSettingValues,
): ScenarioSettingValues {
  const resolved: ScenarioSettingValues = {};
  for (const [id, value] of Object.entries(settings)) {
    const next = value ?? defaults[id];
    if (next !== undefined) resolved[id] = next;
  }
  return resolved;
}

export interface LoadFormValues {
  values: LoadPresetValues;
  settings: ScenarioSettingValues;
}

/** 부하 방식을 바꾼다. 이전 방식의 시작 값 그대로인 항목만 새 방식의 시작 값으로 옮기고 고친 값은 둔다. */
export function switchLoadMode(
  scenarioId: string,
  current: LoadFormValues,
  mode: LoadMode,
  defaults: ScenarioSettingValues,
): LoadFormValues {
  const from = getLoadStart(scenarioId, current.values.mode);
  const to = getLoadStart(scenarioId, mode);
  return {
    values: {
      ...moveUntouched(current.values, from.values, to.values),
      mode,
    },
    settings: moveUntouched(
      current.settings,
      resolveLinkedSettings(from.settings, defaults),
      resolveLinkedSettings(to.settings, defaults),
    ),
  };
}

function moveUntouched<T extends object>(current: T, from: Partial<T>, to: Partial<T>): T {
  const next = { ...current };
  for (const key of Object.keys(to) as (keyof T)[]) {
    const value = to[key];
    if (value !== undefined && current[key] === from[key]) next[key] = value as T[keyof T];
  }
  return next;
}

export const SCENARIO_SETTING_PRESETS: Readonly<Record<string, readonly ScenarioSettingPreset[]>> =
  {
    subscription: [
      {
        id: 'quick-verify',
        name: '빠른 검증 (30초)',
        description: '마감 25초 · 평소 30 → 최고 150 RPS',
        values: {
          totalShares: 5000,
          maxSharesPerUser: 100,
          sharePrice: 10000,
          normalRps: 30,
          peakRps: 150,
          surgeStartBeforeDeadlineSeconds: 10,
          deadlineSeconds: 25,
          afterDeadlineSeconds: 5,
          kafkaConsumerCount: 3,
          kafkaBatchSize: 100,
          inMemoryBatchSize: 100,
          inMemoryFlushIntervalMillis: 100,
          redisStreamBatchSize: 100,
          allocationPartitions: 4,
          postprocessTimeoutSeconds: 60,
        },
      },
      {
        id: 'standard',
        name: '기본 마감 몰림',
        description: '마감 60초 · 평소 50 → 최고 500 RPS (manifest 기본값)',
        values: {
          totalShares: 10000,
          maxSharesPerUser: 100,
          sharePrice: 10000,
          normalRps: 50,
          peakRps: 500,
          surgeStartBeforeDeadlineSeconds: 20,
          deadlineSeconds: 60,
          afterDeadlineSeconds: 10,
          kafkaConsumerCount: 3,
          kafkaBatchSize: 100,
          inMemoryBatchSize: 100,
          inMemoryFlushIntervalMillis: 100,
          redisStreamBatchSize: 100,
          allocationPartitions: 4,
          postprocessTimeoutSeconds: 120,
        },
      },
      {
        id: 'heavy-surge',
        name: '대형 공모주 폭주',
        description: '마감 60초 · 평소 100 → 최고 1,200 RPS',
        values: {
          totalShares: 50000,
          maxSharesPerUser: 200,
          sharePrice: 10000,
          normalRps: 100,
          peakRps: 1200,
          surgeStartBeforeDeadlineSeconds: 25,
          deadlineSeconds: 60,
          afterDeadlineSeconds: 10,
          kafkaConsumerCount: 6,
          kafkaBatchSize: 200,
          inMemoryBatchSize: 200,
          inMemoryFlushIntervalMillis: 50,
          redisStreamBatchSize: 200,
          allocationPartitions: 8,
          postprocessTimeoutSeconds: 180,
        },
      },
      {
        id: 'deadline-spike',
        name: '마감 직전 초단기 스파이크',
        description: '마감 40초 · 마지막 10초 1,500 RPS 집중',
        values: {
          totalShares: 20000,
          maxSharesPerUser: 100,
          sharePrice: 10000,
          normalRps: 30,
          peakRps: 1500,
          surgeStartBeforeDeadlineSeconds: 10,
          deadlineSeconds: 40,
          afterDeadlineSeconds: 10,
          kafkaConsumerCount: 6,
          kafkaBatchSize: 200,
          inMemoryBatchSize: 200,
          inMemoryFlushIntervalMillis: 50,
          redisStreamBatchSize: 200,
          allocationPartitions: 8,
          postprocessTimeoutSeconds: 180,
        },
      },
    ],
  };

export function getScenarioSettingPresets(scenarioId: string): readonly ScenarioSettingPreset[] {
  return SCENARIO_SETTING_PRESETS[scenarioId] ?? [];
}

export function matchesLoadPreset(
  preset: LoadPreset,
  current: LoadPresetValues,
  settings: ScenarioSettingValues = {},
  defaults: ScenarioSettingValues = {},
): boolean {
  const { values } = preset;
  const linked = Object.entries(resolveLinkedSettings(preset.settings ?? {}, defaults));
  return (
    linked.every(([id, value]) => settings[id] === value) &&
    values.mode === current.mode &&
    values.requestsPerSecond === current.requestsPerSecond &&
    values.virtualUsers === current.virtualUsers &&
    values.rampSeconds === current.rampSeconds &&
    values.holdSeconds === current.holdSeconds &&
    values.thinkTimeMillis === current.thinkTimeMillis &&
    values.repeat === current.repeat
  );
}

export function matchesScenarioSettingPreset(
  preset: ScenarioSettingPreset,
  current: Record<string, string | number>,
  visibleIds: readonly string[],
): boolean {
  const targetKeys = visibleIds.filter((id) => id in preset.values);
  if (targetKeys.length === 0) {
    return false;
  }
  return targetKeys.every((id) => current[id] === preset.values[id]);
}
