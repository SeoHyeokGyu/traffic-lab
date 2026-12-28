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

export interface LoadPreset {
  id: string;
  name: string;
  description: string;
  values: LoadPresetValues;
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

export function matchesLoadPreset(preset: LoadPreset, current: LoadPresetValues): boolean {
  const { values } = preset;
  return (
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
