import { describe, expect, it } from 'vitest';
import type { MetricSample, RunDetail } from '../api/contract';
import { aiReportFilename, buildAiReport, formatAiReportJson } from './aiReportExport';

const sampleDetail: RunDetail = {
  runId: '58455e58-7eae-4c64-b1d1-8400c846e7ec',
  batchId: '11111111-1111-1111-1111-111111111111',
  scenarioId: 'subscription',
  strategy: { axisId: 'intake', strategyId: 'kafka' },
  state: 'COMPLETED',
  requestedBy: 'operator',
  createdAt: '2026-12-28T05:00:00Z',
  startedAt: '2026-12-28T05:00:01Z',
  finishedAt: '2026-12-28T05:01:11Z',
  manifestVersion: '2026-12-13.1',
  commits: { 'subscription-service': '178241e' },
  settings: {
    manifestVersion: '2026-12-13.1',
    strategy: { axisId: 'intake', strategyId: 'kafka' },
    settings: { totalShares: 10000, kafkaBatchSize: 100 },
    load: {
      mode: 'FIXED_RATE',
      shape: 'DEADLINE_SURGE',
      requestsPerSecond: 100,
      virtualUsers: 50,
      rampSeconds: 10,
      holdSeconds: 60,
      thinkTimeMillis: 0,
    },
  },
  summary: {
    avgTps: 250,
    maxTps: 500,
    avgSuccessTps: 245,
    latencyMillis: { p50: 12, p95: 48, p99: 215 },
    errorRate: 0.01,
    rejectionRate: 0.02,
    contentionRate: 0,
    scenario: { subscription_pending_count: 1500 },
  },
};

const sampleMetrics: MetricSample[] = [
  {
    runId: sampleDetail.runId,
    second: 1,
    phase: 'HOLD',
    faultActive: false,
    outcomes: { success: 100, rejected: 0, contention: 0, failure: 0 },
    tps: 100,
    successTps: 100,
    latencyMillis: { p50: 8, p95: 15, p99: 30 },
    errorRate: 0,
    rejectionRate: 0,
    contentionRate: 0,
    activeVirtualUsers: 20,
    dbActiveConnections: 5,
    targetCpu: 0.2,
    scenario: { subscription_pending_count: 10 },
  },
  {
    runId: sampleDetail.runId,
    second: 52,
    phase: 'SURGE',
    faultActive: true,
    outcomes: { success: 470, rejected: 10, contention: 0, failure: 20 },
    tps: 500,
    successTps: 470,
    latencyMillis: { p50: 30, p95: 180, p99: 620 },
    errorRate: 0.04,
    rejectionRate: 0.02,
    contentionRate: 0,
    activeVirtualUsers: 80,
    dbActiveConnections: 18,
    targetCpu: 0.85,
    scenario: { subscription_pending_count: 3800 },
  },
];

describe('aiReportExport', () => {
  it('builds a structured AI analysis report with stats and anomalies', () => {
    const report = buildAiReport(sampleDetail, sampleMetrics, null);

    expect(report.schemaVersion).toBe('1.0');
    expect(report.meta.durationSeconds).toBe(70);
    expect(report.meta.commits['subscription-service']).toBe('178241e');
    expect(report.sampleStats.sampleCount).toBe(2);
    expect(report.sampleStats.totalOutcomes).toEqual({
      success: 570,
      rejected: 10,
      contention: 0,
      failure: 20,
    });
    expect(report.sampleStats.peakTps).toBe(500);
    expect(report.sampleStats.maxP99Ms).toBe(620);
    expect(report.sampleStats.maxTargetCpu).toBe(0.85);
    expect(report.sampleStats.scenarioPeaks.subscription_pending_count).toBe(3800);
    expect(report.anomalies.map((a) => a.second)).toEqual([1, 52]);
  });

  it('handles empty samples and formats filename', () => {
    const report = buildAiReport(sampleDetail, []);
    expect(report.sampleStats.peakTps).toBeNull();
    expect(report.anomalies).toEqual([]);
    expect(JSON.parse(formatAiReportJson(sampleDetail, [])).meta.runId).toBe(sampleDetail.runId);
    expect(aiReportFilename(sampleDetail)).toBe('traffic-lab-subscription-kafka-58455e58.json');
  });
});
