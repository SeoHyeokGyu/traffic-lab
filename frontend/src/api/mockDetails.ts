import type { components, MetricSample, Phase, RunDetail, RunSummary } from './contract';
import { getMockRunById, getMockScenarioDetail } from './mock';

type VerifyResult = components['schemas']['VerifyResult'];

const MOCK_RUN_DETAILS_MAP: Record<string, RunDetail> = {
  '9f4c2a10-7b1e-4d3a-9c81-100000000004': {
    runId: '9f4c2a10-7b1e-4d3a-9c81-100000000004',
    batchId: '9f4c2a10-7b1e-4d3a-9c81-000000000004',
    batchIndex: 0,
    scenarioId: 'ticketing',
    strategy: { axisId: 'seat-hold', strategyId: 'pessimistic-lock' },
    state: 'RUNNING',
    requestedBy: 'yang',
    createdAt: '2026-12-06T06:20:00Z',
    startedAt: '2026-12-06T06:20:12Z',
    manifestVersion: '2026-12-06.1',
    settings: {
      manifestVersion: '2026-12-06.1',
      strategy: { axisId: 'seat-hold', strategyId: 'pessimistic-lock' },
      settings: {
        seatCount: 500,
        seatDistribution: 'front-heavy',
        holdTtlSeconds: 20,
        lockTimeoutSeconds: 3,
      },
      load: {
        mode: 'FIXED_USERS',
        shape: 'RAMP_HOLD',
        virtualUsers: 800,
        rampSeconds: 10,
        holdSeconds: 50,
        thinkTimeMillis: 50,
      },
    },
    commits: {
      'platform-api': 'a4f91c2',
      'scenario-ticketing': '8d2e0b7',
      'load-runner': 'c19a5e3',
    },
    summary: {
      avgTps: 412.4,
      maxTps: 498.0,
      avgSuccessTps: 389.1,
      latencyMillis: { p50: 28, p95: 84, p99: 142 },
      errorRate: 0.002,
      rejectionRate: 0.054,
      contentionRate: 0.001,
      scenario: {
        queueLength: 0,
        duplicateSales: 0,
        lockWaitP95: 62,
      },
    },
    verification: {
      passed: true,
      checks: [
        {
          id: 'noDoubleSale',
          passed: true,
          expected: '0',
          actual: '0',
          mismatchCount: 0,
        },
        {
          id: 'confirmedEqualsPaid',
          passed: true,
          expected: '500 = 500',
          actual: '500 = 500',
          mismatchCount: 0,
        },
        {
          id: 'noExpiredHolds',
          passed: true,
          expected: '0',
          actual: '0',
          mismatchCount: 0,
        },
      ],
      mismatches: [],
      mismatchesTruncated: false,
    },
  },
  '9f4c2a10-7b1e-4d3a-9c81-100000000003': {
    runId: '9f4c2a10-7b1e-4d3a-9c81-100000000003',
    batchId: '9f4c2a10-7b1e-4d3a-9c81-000000000003',
    batchIndex: 0,
    scenarioId: 'ticketing',
    strategy: { axisId: 'seat-hold', strategyId: 'optimistic-lock' },
    state: 'QUEUED',
    queuePosition: 1,
    requestedBy: 'yang',
    createdAt: '2026-12-06T06:21:05Z',
    manifestVersion: '2026-12-06.1',
    settings: {
      manifestVersion: '2026-12-06.1',
      strategy: { axisId: 'seat-hold', strategyId: 'optimistic-lock' },
      settings: {
        seatCount: 500,
        seatDistribution: 'front-heavy',
        holdTtlSeconds: 20,
        maxRetries: 3,
      },
      load: {
        mode: 'FIXED_USERS',
        shape: 'RAMP_HOLD',
        virtualUsers: 800,
        rampSeconds: 10,
        holdSeconds: 50,
        thinkTimeMillis: 50,
      },
    },
    commits: {
      'platform-api': 'a4f91c2',
      'scenario-ticketing': '8d2e0b7',
      'load-runner': 'c19a5e3',
    },
  },
  '9f4c2a10-7b1e-4d3a-9c81-100000000002': {
    runId: '9f4c2a10-7b1e-4d3a-9c81-100000000002',
    batchId: '9f4c2a10-7b1e-4d3a-9c81-000000000002',
    batchIndex: 0,
    scenarioId: 'ticketing',
    strategy: { axisId: 'seat-hold', strategyId: 'no-lock' },
    state: 'COMPLETED',
    requestedBy: 'seo',
    createdAt: '2026-12-06T05:50:00Z',
    startedAt: '2026-12-06T05:50:09Z',
    finishedAt: '2026-12-06T05:51:22Z',
    manifestVersion: '2026-12-06.1',
    settings: {
      manifestVersion: '2026-12-06.1',
      strategy: { axisId: 'seat-hold', strategyId: 'no-lock' },
      settings: {
        seatCount: 500,
        seatDistribution: 'front-heavy',
        holdTtlSeconds: 20,
      },
      load: {
        mode: 'FIXED_USERS',
        shape: 'RAMP_HOLD',
        virtualUsers: 800,
        rampSeconds: 10,
        holdSeconds: 50,
        thinkTimeMillis: 50,
      },
    },
    commits: {
      'platform-api': 'a4f91c2',
      'scenario-ticketing': '8d2e0b7',
      'load-runner': 'c19a5e3',
    },
    endReason: {
      code: 'COMPLETED',
      message: '지정된 부하 시간(60초) 완료 후 정합성 검증 종료',
    },
    summary: {
      avgTps: 520.8,
      maxTps: 610.0,
      avgSuccessTps: 518.2,
      latencyMillis: { p50: 14, p95: 36, p99: 61 },
      errorRate: 0.0,
      rejectionRate: 0.005,
      contentionRate: 0.0,
      scenario: {
        queueLength: 0,
        duplicateSales: 17,
        lockWaitP95: 0,
      },
    },
    verification: {
      passed: false,
      checks: [
        {
          id: 'noDoubleSale',
          passed: false,
          expected: '0',
          actual: '17',
          mismatchCount: 17,
        },
        {
          id: 'confirmedEqualsPaid',
          passed: false,
          expected: '500 = 500',
          actual: '517 != 500',
          mismatchCount: 17,
        },
        {
          id: 'noExpiredHolds',
          passed: true,
          expected: '0',
          actual: '0',
          mismatchCount: 0,
        },
      ],
      mismatches: [
        {
          checkId: 'noDoubleSale',
          detail: '좌석 A-03: 확정 2건 (user-041, user-188)',
        },
        {
          checkId: 'noDoubleSale',
          detail: '좌석 A-12: 확정 3건 (user-031, user-087, user-412)',
        },
        {
          checkId: 'noDoubleSale',
          detail: '좌석 B-07: 확정 2건 (user-209, user-514)',
        },
        {
          checkId: 'confirmedEqualsPaid',
          detail: '확정 좌석 517건 중 결제 완료 레코드 500건 (초과 확정 17건)',
        },
      ],
      mismatchesTruncated: true,
    },
  },
  '9f4c2a10-7b1e-4d3a-9c81-100000000001': {
    runId: '9f4c2a10-7b1e-4d3a-9c81-100000000001',
    batchId: '9f4c2a10-7b1e-4d3a-9c81-000000000001',
    batchIndex: 0,
    scenarioId: 'subscription',
    strategy: { axisId: 'intake', strategyId: 'kafka' },
    state: 'COMPLETED',
    requestedBy: 'kim',
    createdAt: '2026-12-06T04:40:00Z',
    startedAt: '2026-12-06T04:40:15Z',
    finishedAt: '2026-12-06T04:41:55Z',
    manifestVersion: '2026-12-13.1',
    settings: {
      manifestVersion: '2026-12-13.1',
      strategy: { axisId: 'intake', strategyId: 'kafka' },
      settings: {
        totalShares: 10000,
        maxSharesPerUser: 100,
      },
      load: {
        mode: 'FIXED_RATE',
        shape: 'DEADLINE_SURGE',
        requestsPerSecond: 800,
        virtualUsers: 1200,
        rampSeconds: 10,
        holdSeconds: 50,
        thinkTimeMillis: 0,
      },
    },
    faults: [
      {
        kind: 'LATENCY',
        target: 'subscription-db',
        startAtSecond: 25,
        durationSeconds: 15,
        latencyMillis: 120,
        jitterMillis: 30,
      },
    ],
    commits: {
      'platform-api': 'a4f91c2',
      'scenario-subscription': '3e7c9d1',
      'load-runner': 'c19a5e3',
    },
    endReason: {
      code: 'COMPLETED',
      message: '마감 폭주 부하 및 배정 후처리 완료',
    },
    summary: {
      avgTps: 785.0,
      maxTps: 1180.0,
      avgSuccessTps: 781.4,
      latencyMillis: { p50: 9, p95: 24, p99: 48 },
      errorRate: 0.001,
      rejectionRate: 0.004,
      contentionRate: 0.0,
      scenario: {
        kafkaLag: 0,
        batchProgress: 100,
      },
    },
    verification: {
      passed: true,
      checks: [
        {
          id: 'noLoss',
          passed: true,
          expected: '46884 = 46884',
          actual: '46884 = 46884',
          mismatchCount: 0,
        },
        {
          id: 'noAfterDeadline',
          passed: true,
          expected: '0',
          actual: '0',
          mismatchCount: 0,
        },
      ],
      mismatches: [],
      mismatchesTruncated: false,
    },
  },
};

function synthesizeDetailFromSummary(summary: RunSummary): RunDetail {
  const scenarioDetail = getMockScenarioDetail(summary.scenarioId);
  const manifestVersion = scenarioDetail?.manifest.version ?? '2026-12-06.1';

  const defaultSettings: Record<string, unknown> = {};
  if (scenarioDetail) {
    for (const setting of scenarioDetail.manifest.settings) {
      if (setting.defaultValue !== undefined) {
        defaultSettings[setting.id] = setting.defaultValue;
      }
    }
  }

  const verification: VerifyResult | undefined =
    summary.state === 'COMPLETED'
      ? {
          passed: true,
          checks:
            scenarioDetail?.manifest.verificationChecks.map((check) => ({
              id: check.id,
              passed: true,
              expected: '0',
              actual: '0',
              mismatchCount: 0,
            })) ?? [],
          mismatches: [],
          mismatchesTruncated: false,
        }
      : undefined;

  return {
    ...summary,
    manifestVersion,
    settings: {
      manifestVersion,
      strategy: summary.strategy,
      settings: defaultSettings,
      load: {
        mode: 'FIXED_USERS',
        shape: 'RAMP_HOLD',
        virtualUsers: 500,
        rampSeconds: 10,
        holdSeconds: 50,
        thinkTimeMillis: 50,
      },
    },
    commits: {
      'platform-api': 'a4f91c2',
      [`scenario-${summary.scenarioId}`]: '8d2e0b7',
      'load-runner': 'c19a5e3',
    },
    endReason:
      summary.state === 'COMPLETED'
        ? { code: 'COMPLETED', message: '실험이 정상 종료되었습니다.' }
        : undefined,
    verification,
  };
}

export function getMockRunDetail(runId: string): RunDetail | null {
  const preset = MOCK_RUN_DETAILS_MAP[runId];
  if (preset) return preset;

  const summary = getMockRunById(runId);
  if (!summary) return null;
  return synthesizeDetailFromSummary(summary);
}

export function getAllMockRunDetails(): RunDetail[] {
  return Object.values(MOCK_RUN_DETAILS_MAP);
}

function hashString(input: string): number {
  let hash = 2166136261;
  for (let i = 0; i < input.length; i += 1) {
    hash ^= input.charCodeAt(i);
    hash = Math.imul(hash, 16777619);
  }
  return hash >>> 0;
}

function deterministicUnit(seed: number, step: number): number {
  const x = Math.sin(seed * 0.001 + step * 12.9898) * 43758.5453;
  return x - Math.floor(x);
}

export function getMockRunMetrics(runId: string): MetricSample[] {
  const detail = getMockRunDetail(runId);
  const seed = hashString(runId);

  const scenarioId = detail?.scenarioId ?? 'ticketing';
  const strategyId = detail?.strategy.strategyId ?? 'pessimistic-lock';
  const baseTps = detail?.summary?.avgTps ?? 420;
  const baseP50 = detail?.summary?.latencyMillis?.p50 ?? 24;
  const baseP95 = detail?.summary?.latencyMillis?.p95 ?? 72;
  const baseP99 = detail?.summary?.latencyMillis?.p99 ?? 125;
  const baseErrorRate = detail?.summary?.errorRate ?? 0.002;
  const baseRejectionRate = detail?.summary?.rejectionRate ?? 0.04;
  const baseContentionRate = detail?.summary?.contentionRate ?? 0.005;
  const targetUsers = detail?.settings.load.virtualUsers ?? 800;

  const fault = detail?.faults?.[0];
  const faultStart = fault?.startAtSecond ?? -1;
  const faultEnd =
    fault !== undefined
      ? fault.durationSeconds !== undefined
        ? faultStart + fault.durationSeconds
        : 60
      : -1;

  const samples: MetricSample[] = [];

  for (let second = 0; second < 60; second += 1) {
    const phase: Phase = second < 10 ? 'RAMP' : 'HOLD';
    const rampFactor = phase === 'RAMP' ? (second + 1) / 10 : 1;
    const faultActive = faultStart >= 0 && second >= faultStart && second < faultEnd;

    const jitter = (deterministicUnit(seed, second) - 0.5) * 0.14;
    const wave = Math.sin((second / 60) * Math.PI * 3) * 0.05;
    const faultThroughputFactor = faultActive ? 0.72 : 1;
    const faultLatencyFactor = faultActive ? 2.4 : 1;

    const tps = Math.max(
      1,
      Math.round(baseTps * rampFactor * (1 + jitter + wave) * faultThroughputFactor * 10) / 10,
    );

    const errorRate = Math.min(
      0.5,
      Math.max(
        0,
        Number(
          (
            baseErrorRate +
            (faultActive ? 0.045 : 0) +
            deterministicUnit(seed + 17, second) * 0.003
          ).toFixed(4),
        ),
      ),
    );

    const rejectionRate = Math.min(
      0.5,
      Math.max(
        0,
        Number(
          (
            baseRejectionRate * rampFactor +
            (faultActive ? 0.03 : 0) +
            deterministicUnit(seed + 31, second) * 0.008
          ).toFixed(4),
        ),
      ),
    );

    const contentionRate = Math.min(
      0.3,
      Math.max(
        0,
        Number(
          (baseContentionRate * rampFactor + deterministicUnit(seed + 47, second) * 0.002).toFixed(
            4,
          ),
        ),
      ),
    );

    const totalNonSuccessRate = Math.min(0.95, errorRate + rejectionRate + contentionRate);
    const successRate = 1 - totalNonSuccessRate;

    const totalCount = Math.max(1, Math.round(tps));
    const failure = Math.round(totalCount * errorRate);
    const rejected = Math.round(totalCount * rejectionRate);
    const contention = Math.round(totalCount * contentionRate);
    const success = Math.max(0, totalCount - failure - rejected - contention);
    const successTps = Math.round(tps * successRate * 10) / 10;

    const latencyJitter = 0.9 + deterministicUnit(seed + 71, second) * 0.25;
    const p50 = Math.max(
      1,
      Math.round(baseP50 * (0.6 + 0.4 * rampFactor) * latencyJitter * faultLatencyFactor),
    );
    const p95 = Math.max(
      p50 + 2,
      Math.round(baseP95 * (0.6 + 0.4 * rampFactor) * latencyJitter * faultLatencyFactor),
    );
    const p99 = Math.max(
      p95 + 4,
      Math.round(baseP99 * (0.6 + 0.4 * rampFactor) * latencyJitter * faultLatencyFactor),
    );

    const activeVirtualUsers = Math.round(targetUsers * rampFactor);
    const dbActiveConnections = Math.min(
      50,
      Math.max(
        2,
        Math.round((strategyId === 'kafka' ? 14 : 34) * rampFactor * (faultActive ? 1.35 : 1)),
      ),
    );
    const targetCpu = Math.min(
      0.98,
      Number(
        (
          (0.25 + 0.48 * rampFactor + deterministicUnit(seed + 89, second) * 0.08) *
          (faultActive ? 1.15 : 1)
        ).toFixed(3),
      ),
    );

    const scenarioMetrics: Record<string, number | null> =
      scenarioId === 'subscription'
        ? {
            pendingCount:
              strategyId === 'kafka' ||
              strategyId === 'in-memory-batch' ||
              strategyId === 'redis-stream'
                ? Math.round(
                    (faultActive ? 420 : 65) *
                      rampFactor *
                      (0.8 + deterministicUnit(seed + 101, second) * 0.4),
                  )
                : 0,
            allocationProgress: second >= 55 ? Math.min(1, (second - 54) * 0.2) : 0,
          }
        : {
            queueLength: strategyId === 'redis-queue' ? Math.round(180 * rampFactor) : 0,
            duplicateSales:
              strategyId === 'no-lock' ? Math.min(17, Math.floor((second / 60) * 18)) : 0,
            lockWaitP95:
              strategyId === 'pessimistic-lock'
                ? Math.round(p95 * 0.7)
                : strategyId === 'redis-distributed-lock'
                  ? Math.round(p95 * 0.45)
                  : 0,
          };

    samples.push({
      runId,
      second,
      phase,
      faultActive,
      outcomes: {
        success,
        rejected,
        contention,
        failure,
      },
      tps,
      successTps,
      latencyMillis: { p50, p95, p99 },
      errorRate,
      rejectionRate,
      contentionRate,
      activeVirtualUsers,
      dbActiveConnections,
      targetCpu,
      scenario: scenarioMetrics,
    });
  }

  return samples;
}
