import type { MetricSample, RunDetail, ScenarioDetail } from '../api/contract';

export interface AiAnomalySample {
  second: number;
  phase: MetricSample['phase'];
  faultActive: boolean;
  tps: number;
  successTps: number;
  p99Ms: number | null;
  errorRate: number;
  rejectionRate: number;
  contentionRate: number;
  dbActiveConnections: number | null;
  targetCpu: number | null;
  scenario: Record<string, number | null>;
}

export interface AiRunReport {
  schemaVersion: '1.0';
  meta: {
    runId: string;
    batchId: string;
    scenarioId: string;
    scenarioName: string;
    strategy: RunDetail['strategy'];
    state: RunDetail['state'];
    endReason: RunDetail['endReason'] | null;
    commits: Record<string, string>;
    createdAt: string;
    startedAt: string | null;
    finishedAt: string | null;
    durationSeconds: number | null;
  };
  settings: RunDetail['settings'];
  faults: NonNullable<RunDetail['faults']>;
  summary: RunDetail['summary'] | null;
  verification: RunDetail['verification'] | null;
  sampleStats: {
    sampleCount: number;
    totalOutcomes: {
      success: number;
      rejected: number;
      contention: number;
      failure: number;
    };
    peakTps: number | null;
    maxP99Ms: number | null;
    maxErrorRate: number | null;
    maxDbActiveConnections: number | null;
    maxTargetCpu: number | null;
    scenarioPeaks: Record<string, number>;
  };
  anomalies: AiAnomalySample[];
}

function toAnomalySample(sample: MetricSample): AiAnomalySample {
  return {
    second: sample.second,
    phase: sample.phase,
    faultActive: sample.faultActive,
    tps: sample.tps,
    successTps: sample.successTps,
    p99Ms: sample.latencyMillis.p99 ?? null,
    errorRate: sample.errorRate,
    rejectionRate: sample.rejectionRate,
    contentionRate: sample.contentionRate,
    dbActiveConnections: sample.dbActiveConnections ?? null,
    targetCpu: sample.targetCpu ?? null,
    scenario: sample.scenario,
  };
}

function maxNullable(values: Array<number | null | undefined>): number | null {
  let max: number | null = null;
  for (const value of values) {
    if (value !== null && value !== undefined && (max === null || value > max)) {
      max = value;
    }
  }
  return max;
}

export function buildAiReport(
  detail: RunDetail,
  samples: MetricSample[],
  scenarioDetail?: ScenarioDetail | null,
): AiRunReport {
  const durationSeconds =
    detail.startedAt && detail.finishedAt
      ? Math.max(
          0,
          Number(
            (
              (new Date(detail.finishedAt).getTime() - new Date(detail.startedAt).getTime()) /
              1000
            ).toFixed(2),
          ),
        )
      : null;

  const totalOutcomes = samples.reduce(
    (acc, s) => ({
      success: acc.success + s.outcomes.success,
      rejected: acc.rejected + s.outcomes.rejected,
      contention: acc.contention + s.outcomes.contention,
      failure: acc.failure + s.outcomes.failure,
    }),
    { success: 0, rejected: 0, contention: 0, failure: 0 },
  );

  const scenarioPeaks: Record<string, number> = {};
  for (const sample of samples) {
    for (const [key, value] of Object.entries(sample.scenario ?? {})) {
      if (value !== null && value !== undefined) {
        scenarioPeaks[key] =
          scenarioPeaks[key] === undefined ? value : Math.max(scenarioPeaks[key], value);
      }
    }
  }

  // 전체 시계열 대신 p99 상위, 에러 발생, 장애 적용 구간의 대표 초(최대 8개)만 추려 토큰 효율과 진단 정확도를 높인다.
  const anomalySeconds = new Set<number>();
  for (const sample of [...samples]
    .sort((a, b) => (b.latencyMillis.p99 ?? 0) - (a.latencyMillis.p99 ?? 0))
    .slice(0, 4)) {
    anomalySeconds.add(sample.second);
  }
  for (const sample of [...samples]
    .filter((s) => s.errorRate > 0)
    .sort((a, b) => b.errorRate - a.errorRate)
    .slice(0, 3)) {
    anomalySeconds.add(sample.second);
  }
  for (const sample of samples.filter((s) => s.faultActive).slice(0, 2)) {
    anomalySeconds.add(sample.second);
  }

  const anomalies = samples
    .filter((s) => anomalySeconds.has(s.second))
    .sort((a, b) => a.second - b.second)
    .slice(0, 8)
    .map(toAnomalySample);

  return {
    schemaVersion: '1.0',
    meta: {
      runId: detail.runId,
      batchId: detail.batchId,
      scenarioId: detail.scenarioId,
      scenarioName: scenarioDetail?.manifest.name ?? detail.scenarioId,
      strategy: detail.strategy,
      state: detail.state,
      endReason: detail.endReason ?? null,
      commits: detail.commits ?? {},
      createdAt: detail.createdAt,
      startedAt: detail.startedAt ?? null,
      finishedAt: detail.finishedAt ?? null,
      durationSeconds,
    },
    settings: detail.settings,
    faults: detail.faults ?? [],
    summary: detail.summary ?? null,
    verification: detail.verification ?? null,
    sampleStats: {
      sampleCount: samples.length,
      totalOutcomes,
      peakTps: maxNullable(samples.map((s) => s.tps)),
      maxP99Ms: maxNullable(samples.map((s) => s.latencyMillis.p99)),
      maxErrorRate: maxNullable(samples.map((s) => s.errorRate)),
      maxDbActiveConnections: maxNullable(samples.map((s) => s.dbActiveConnections)),
      maxTargetCpu: maxNullable(samples.map((s) => s.targetCpu)),
      scenarioPeaks,
    },
    anomalies,
  };
}

export function formatAiReportJson(
  detail: RunDetail,
  samples: MetricSample[],
  scenarioDetail?: ScenarioDetail | null,
): string {
  return JSON.stringify(buildAiReport(detail, samples, scenarioDetail), null, 2);
}

export function aiReportFilename(detail: RunDetail): string {
  return `traffic-lab-${detail.scenarioId}-${detail.strategy.strategyId}-${detail.runId.slice(0, 8)}.json`;
}
