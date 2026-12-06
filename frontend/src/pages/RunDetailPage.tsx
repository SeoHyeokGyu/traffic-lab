import {
  Activity,
  AlertTriangle,
  ArrowLeft,
  CheckCircle2,
  Clock,
  Gauge,
  GitCommitHorizontal,
  ShieldAlert,
  ShieldCheck,
  SlidersHorizontal,
  XCircle,
  Zap,
} from 'lucide-react';
import { useEffect, useMemo, useState } from 'react';
import { Link, useParams } from 'react-router';
import { apiClient } from '../api/client';
import type { EndReason, MetricSample, RunDetail, ScenarioDetail } from '../api/contract';
import { getMockRunDetail, getMockRunMetrics } from '../api/mockDetails';
import { RunStateBadge } from '../components/RunStateBadge';

const END_REASON_LABELS: Record<EndReason['code'], string> = {
  COMPLETED: '정상 완료',
  CANCELLED_BY_USER: '사용자 취소',
  BATCH_CANCELLED: '묶음 취소',
  KILL_SWITCH: '킬 스위치 중단',
  AUTO_ABORT: '안전장치 자동 중단',
  TARGET_UNAVAILABLE: '대상 서비스 응답 불가',
  PREPARE_FAILED: '데이터 준비 실패',
  LOAD_ERROR: '부하 생성 오류',
  POSTPROCESS_TIMEOUT: '후처리 시간 초과',
  VERIFY_ERROR: '검증 실행 오류',
};

const LOAD_MODE_LABELS: Record<string, string> = {
  FIXED_USERS: '가상 사용자 수 고정 (FIXED_USERS)',
  FIXED_RATE: '초당 요청 수 고정 (FIXED_RATE)',
};

const LOAD_SHAPE_LABELS: Record<string, string> = {
  RAMP_HOLD: '점진 증가 후 유지 (RAMP_HOLD)',
  DEADLINE_SURGE: '마감 직전 폭주 (DEADLINE_SURGE)',
};

function formatPercent(rate?: number): string {
  if (rate === undefined) return '-';
  return `${(rate * 100).toFixed(2)}%`;
}

function formatNumber(value?: number, digits = 1): string {
  if (value === undefined) return '-';
  return value.toLocaleString('ko-KR', { maximumFractionDigits: digits });
}

function formatDateTime(iso?: string): string {
  if (!iso) return '-';
  return new Date(iso).toLocaleString('ko-KR', {
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
  });
}

interface SeriesLine {
  label: string;
  color: string;
  values: number[];
}

interface SvgTimeSeriesChartProps {
  title: string;
  unit: string;
  samples: MetricSample[];
  series: SeriesLine[];
}

function SvgTimeSeriesChart({ title, unit, samples, series }: SvgTimeSeriesChartProps) {
  const width = 640;
  const height = 210;
  const padLeft = 46;
  const padRight = 14;
  const padTop = 16;
  const padBottom = 26;
  const plotW = width - padLeft - padRight;
  const plotH = height - padTop - padBottom;

  const maxVal = useMemo(() => {
    let max = 1;
    for (const s of series) {
      for (const v of s.values) {
        if (v > max) max = v;
      }
    }
    return Math.ceil(max * 1.12);
  }, [series]);

  const count = Math.max(samples.length, 2);
  const xForIndex = (idx: number) => padLeft + (idx / (count - 1)) * plotW;
  const yForValue = (val: number) => padTop + plotH - (val / maxVal) * plotH;

  const rampEndIdx = samples.findIndex((s) => s.phase !== 'RAMP');
  const rampWidth =
    rampEndIdx > 0 ? xForIndex(rampEndIdx) - padLeft : 0;

  const faultWindows: Array<{ start: number; end: number }> = [];
  let activeStart: number | null = null;
  samples.forEach((sample, idx) => {
    if (sample.faultActive && activeStart === null) {
      activeStart = idx;
    } else if (!sample.faultActive && activeStart !== null) {
      faultWindows.push({ start: activeStart, end: idx - 1 });
      activeStart = null;
    }
  });
  if (activeStart !== null) {
    faultWindows.push({ start: activeStart, end: samples.length - 1 });
  }

  const yTicks = [0, 0.25, 0.5, 0.75, 1];
  const xTicks = [0, 10, 20, 30, 40, 50, 59].filter((t) => t < samples.length);

  return (
    <div className="rounded-xl border border-slate-800 bg-slate-900/60 p-4">
      <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
        <h3 className="text-sm font-semibold text-white">
          {title} <span className="font-normal text-slate-400">({unit})</span>
        </h3>
        <div className="flex flex-wrap items-center gap-3 text-xs text-slate-400">
          {series.map((line) => (
            <span key={line.label} className="inline-flex items-center gap-1.5">
              <span className="h-2 w-2 rounded-full" style={{ backgroundColor: line.color }} />
              {line.label}
            </span>
          ))}
          {faultWindows.length > 0 && (
            <span className="inline-flex items-center gap-1.5 text-rose-300">
              <span className="h-2 w-2 rounded-sm bg-rose-500/40 ring-1 ring-rose-400/60" />
              장애 주입 구간
            </span>
          )}
        </div>
      </div>

      <svg
        viewBox={`0 0 ${width} ${height}`}
        className="h-52 w-full overflow-visible"
        role="img"
        aria-label={title}
      >
        {/* RAMP background */}
        {rampWidth > 0 && (
          <rect
            x={padLeft}
            y={padTop}
            width={rampWidth}
            height={plotH}
            fill="rgba(99, 102, 241, 0.08)"
          />
        )}

        {/* Fault active bands */}
        {faultWindows.map((win) => {
          const x1 = xForIndex(win.start);
          const x2 = xForIndex(win.end);
          return (
            <rect
              key={`${win.start}-${win.end}`}
              x={x1}
              y={padTop}
              width={Math.max(4, x2 - x1)}
              height={plotH}
              fill="rgba(244, 63, 94, 0.16)"
            />
          );
        })}

        {/* Horizontal grid lines & Y ticks */}
        {yTicks.map((ratio) => {
          const val = Math.round(maxVal * ratio);
          const y = yForValue(val);
          return (
            <g key={ratio}>
              <line
                x1={padLeft}
                y1={y}
                x2={width - padRight}
                y2={y}
                stroke="rgba(148, 163, 184, 0.14)"
                strokeDasharray="3 3"
              />
              <text
                x={padLeft - 6}
                y={y + 3}
                textAnchor="end"
                className="fill-slate-500 font-mono text-[10px]"
              >
                {val}
              </text>
            </g>
          );
        })}

        {/* X axis ticks */}
        {xTicks.map((sec) => (
          <text
            key={sec}
            x={xForIndex(sec)}
            y={height - 6}
            textAnchor="middle"
            className="fill-slate-500 font-mono text-[10px]"
          >
            {sec}s
          </text>
        ))}

        {/* Phase labels */}
        {rampWidth > 28 && (
          <text
            x={padLeft + 6}
            y={padTop + 12}
            className="fill-indigo-300/70 font-mono text-[9px]"
          >
            RAMP
          </text>
        )}
        <text
          x={padLeft + rampWidth + 8}
          y={padTop + 12}
          className="fill-slate-500 font-mono text-[9px]"
        >
          HOLD
        </text>

        {/* Data lines */}
        {series.map((line) => {
          const points = line.values
            .map((v, idx) => `${xForIndex(idx).toFixed(1)},${yForValue(v).toFixed(1)}`)
            .join(' ');
          return (
            <polyline
              key={line.label}
              fill="none"
              stroke={line.color}
              strokeWidth={2}
              strokeLinejoin="round"
              strokeLinecap="round"
              points={points}
            />
          );
        })}
      </svg>
    </div>
  );
}

export function RunDetailPage() {
  const { runId } = useParams<{ runId: string }>();
  const [scenarioDetail, setScenarioDetail] = useState<ScenarioDetail | null>(null);

  const detail: RunDetail | null = useMemo(
    () => (runId ? getMockRunDetail(runId) : null),
    [runId],
  );

  const samples: MetricSample[] = useMemo(
    () => (runId && detail ? getMockRunMetrics(runId) : []),
    [runId, detail],
  );

  useEffect(() => {
    let cancelled = false;
    async function loadScenario() {
      if (!detail) {
        setScenarioDetail(null);
        return;
      }
      const result = await apiClient.getScenario(detail.scenarioId);
      if (!cancelled) {
        setScenarioDetail(result);
      }
    }
    void loadScenario();
    return () => {
      cancelled = true;
    };
  }, [detail]);

  if (!detail) {
    return (
      <div className="mx-auto max-w-3xl rounded-2xl border border-slate-800 bg-slate-900/60 p-8 text-center">
        <XCircle className="mx-auto h-10 w-10 text-rose-400" />
        <h1 className="mt-4 text-xl font-semibold text-white">실험 결과를 찾을 수 없습니다</h1>
        <p className="mt-2 text-sm text-slate-400">
          요청한 실험 ID(<span className="font-mono text-slate-300">{runId ?? '-'}</span>)가 존재하지
          않습니다.
        </p>
        <Link
          to="/runs"
          className="mt-6 inline-flex items-center gap-2 rounded-lg bg-slate-800 px-4 py-2 text-sm font-medium text-slate-200 transition hover:bg-slate-700"
        >
          <ArrowLeft className="h-4 w-4" />
          실행 이력으로 돌아가기
        </Link>
      </div>
    );
  }

  const checkDescriptions = new Map<string, string>(
    scenarioDetail?.manifest.verificationChecks.map((c) => [c.id, c.description]) ?? [],
  );

  const isLive =
    detail.state === 'QUEUED' ||
    detail.state === 'PREPARING' ||
    detail.state === 'RUNNING' ||
    detail.state === 'VERIFYING';

  const summary = detail.summary;
  const verification = detail.verification;

  const tpsSeries: SeriesLine[] = [
    { label: '전체 TPS', color: '#818cf8', values: samples.map((s) => s.tps) },
    { label: '성공 TPS', color: '#34d399', values: samples.map((s) => s.successTps) },
  ];

  const latencySeries: SeriesLine[] = [
    { label: 'p50', color: '#38bdf8', values: samples.map((s) => s.latencyMillis.p50 ?? 0) },
    { label: 'p95', color: '#fbbf24', values: samples.map((s) => s.latencyMillis.p95 ?? 0) },
    { label: 'p99', color: '#fb7185', values: samples.map((s) => s.latencyMillis.p99 ?? 0) },
  ];

  return (
    <div className="mx-auto max-w-6xl space-y-8">
      <div className="flex items-center justify-between">
        <Link
          to="/runs"
          className="inline-flex items-center gap-1.5 text-xs font-medium text-slate-400 transition hover:text-slate-200"
        >
          <ArrowLeft className="h-3.5 w-3.5" />
          실행 이력으로 돌아가기
        </Link>
        <span className="font-mono text-xs text-slate-500">Run ID: {detail.runId}</span>
      </div>

      {/* Header */}
      <section className="rounded-2xl border border-slate-800/90 bg-gradient-to-br from-slate-900 via-slate-900 to-indigo-950/35 p-6">
        <div className="flex flex-col justify-between gap-5 lg:flex-row lg:items-start">
          <div className="space-y-3">
            <div className="flex flex-wrap items-center gap-2">
              <span className="inline-flex items-center rounded-md border border-indigo-500/30 bg-indigo-500/10 px-2 py-0.5 font-mono text-xs text-indigo-300">
                S-05 · RUN DETAIL
              </span>
              <RunStateBadge state={detail.state} />
              {detail.endReason && (
                <span className="inline-flex items-center gap-1.5 rounded-full border border-slate-700 bg-slate-800/80 px-2.5 py-0.5 text-xs text-slate-300">
                  종료 사유: {END_REASON_LABELS[detail.endReason.code] ?? detail.endReason.code}
                </span>
              )}
            </div>

            <div>
              <h1 className="text-2xl font-semibold tracking-tight text-white">
                {scenarioDetail?.manifest.name ?? detail.scenarioId}{' '}
                <span className="ml-1 rounded-md bg-slate-800 px-2 py-0.5 font-mono text-base font-normal text-indigo-300">
                  {detail.strategy.strategyId}
                </span>
              </h1>
              {detail.endReason?.message && (
                <p className="mt-1.5 text-sm text-slate-400">{detail.endReason.message}</p>
              )}
            </div>

            <div className="flex flex-wrap items-center gap-x-5 gap-y-1 text-xs text-slate-400">
              <span>
                비교 축: <span className="font-mono text-slate-200">{detail.strategy.axisId}</span>
              </span>
              <span>
                실행자: <span className="text-slate-200">{detail.requestedBy}</span>
              </span>
              <span>요청: {formatDateTime(detail.createdAt)}</span>
              {detail.startedAt && <span>시작: {formatDateTime(detail.startedAt)}</span>}
              {detail.finishedAt && <span>종료: {formatDateTime(detail.finishedAt)}</span>}
            </div>
          </div>

          <div className="flex shrink-0 flex-wrap items-center gap-2.5">
            {isLive && (
              <Link
                to={`/runs/${detail.runId}/monitor`}
                className="inline-flex items-center gap-2 rounded-lg border border-indigo-500/40 bg-indigo-500/15 px-3.5 py-2 text-sm font-medium text-indigo-300 transition hover:bg-indigo-500/25"
              >
                <Activity className="h-4 w-4" />
                실시간 모니터
              </Link>
            )}
            <Link
              to={`/scenarios/${detail.scenarioId}/new`}
              className="inline-flex items-center gap-2 rounded-lg bg-indigo-500 px-4 py-2 text-sm font-medium text-white transition hover:bg-indigo-400"
            >
              <SlidersHorizontal className="h-4 w-4" />
              새 실험 설정
            </Link>
          </div>
        </div>
      </section>

      {/* Summary KPI Cards */}
      <section className="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
        <div className="rounded-xl border border-slate-800 bg-slate-900/60 p-5">
          <div className="flex items-center justify-between text-xs font-medium text-slate-400">
            <span>평균 / 최대 TPS</span>
            <Zap className="h-4 w-4 text-indigo-400" />
          </div>
          <p className="mt-3 font-mono text-2xl font-semibold tabular-nums text-white">
            {formatNumber(summary?.avgTps)}
          </p>
          <p className="mt-1 text-xs tabular-nums text-slate-400">
            최대 TPS: <span className="font-mono text-slate-200">{formatNumber(summary?.maxTps)}</span>
          </p>
        </div>

        <div className="rounded-xl border border-slate-800 bg-slate-900/60 p-5">
          <div className="flex items-center justify-between text-xs font-medium text-slate-400">
            <span>성공 TPS</span>
            <CheckCircle2 className="h-4 w-4 text-emerald-400" />
          </div>
          <p className="mt-3 font-mono text-2xl font-semibold tabular-nums text-emerald-300">
            {formatNumber(summary?.avgSuccessTps)}
          </p>
          <p className="mt-1 text-xs text-slate-500">정상 처리된 주 요청 기준</p>
        </div>

        <div className="rounded-xl border border-slate-800 bg-slate-900/60 p-5">
          <div className="flex items-center justify-between text-xs font-medium text-slate-400">
            <span>응답 지연 (p50 / p95 / p99)</span>
            <Clock className="h-4 w-4 text-sky-400" />
          </div>
          <p className="mt-3 font-mono text-2xl font-semibold tabular-nums text-white">
            {summary?.latencyMillis?.p99 !== undefined ? `${summary.latencyMillis.p99} ms` : '-'}
          </p>
          <p className="mt-1 font-mono text-xs tabular-nums text-slate-400">
            p50 {summary?.latencyMillis?.p50 ?? '-'}ms · p95 {summary?.latencyMillis?.p95 ?? '-'}ms
          </p>
        </div>

        <div className="rounded-xl border border-slate-800 bg-slate-900/60 p-5">
          <div className="flex items-center justify-between text-xs font-medium text-slate-400">
            <span>에러 · 거절 · 경합 실패율</span>
            <Gauge className="h-4 w-4 text-amber-400" />
          </div>
          <p className="mt-3 font-mono text-2xl font-semibold tabular-nums text-white">
            {formatPercent(summary?.errorRate)}
          </p>
          <p className="mt-1 font-mono text-xs tabular-nums text-slate-400">
            거절 {formatPercent(summary?.rejectionRate)} · 경합{' '}
            {formatPercent(summary?.contentionRate)}
          </p>
        </div>
      </section>

      {/* Verification Result Card */}
      <section className="rounded-2xl border border-slate-800 bg-slate-900/60 p-6">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div className="flex items-center gap-2.5">
            {verification ? (
              verification.passed ? (
                <ShieldCheck className="h-5 w-5 text-emerald-400" />
              ) : (
                <ShieldAlert className="h-5 w-5 text-rose-400" />
              )
            ) : (
              <ShieldCheck className="h-5 w-5 text-slate-500" />
            )}
            <div>
              <h2 className="text-lg font-semibold text-white">정합성 검증 결과</h2>
              <p className="text-xs text-slate-400">
                실험 종료 후 데이터베이스 및 상태 불변식을 자동 검증한 결과입니다.
              </p>
            </div>
          </div>

          {verification ? (
            <span
              className={`inline-flex items-center gap-1.5 rounded-full border px-3 py-1 text-xs font-semibold ${
                verification.passed
                  ? 'border-emerald-500/30 bg-emerald-500/15 text-emerald-300'
                  : 'border-rose-500/30 bg-rose-500/15 text-rose-300'
              }`}
            >
              {verification.passed ? (
                <>
                  <CheckCircle2 className="h-3.5 w-3.5" />
                  검증 통과
                </>
              ) : (
                <>
                  <AlertTriangle className="h-3.5 w-3.5" />
                  검증 실패
                </>
              )}
            </span>
          ) : (
            <span className="rounded-full border border-slate-700 bg-slate-800 px-3 py-1 text-xs text-slate-400">
              검증 대기 중
            </span>
          )}
        </div>

        {verification ? (
          <div className="mt-5 space-y-5">
            <div className="overflow-x-auto rounded-xl border border-slate-800">
              <table className="w-full min-w-[600px] border-collapse text-left text-sm">
                <thead>
                  <tr className="border-b border-slate-800 bg-slate-900/90 text-xs font-medium text-slate-400">
                    <th className="px-4 py-3">검증 항목</th>
                    <th className="px-4 py-3">결과</th>
                    <th className="px-4 py-3">기대값</th>
                    <th className="px-4 py-3">실제값</th>
                    <th className="px-4 py-3 text-right">불일치 건수</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-slate-800/70">
                  {verification.checks.map((check) => (
                    <tr key={check.id} className="transition hover:bg-slate-800/30">
                      <td className="px-4 py-3">
                        <div className="font-mono text-xs font-medium text-indigo-300">
                          {check.id}
                        </div>
                        {checkDescriptions.has(check.id) && (
                          <div className="mt-0.5 text-xs text-slate-400">
                            {checkDescriptions.get(check.id)}
                          </div>
                        )}
                      </td>
                      <td className="px-4 py-3">
                        <span
                          className={`inline-flex items-center gap-1 rounded-full border px-2 py-0.5 text-xs font-medium ${
                            check.passed
                              ? 'border-emerald-500/30 bg-emerald-500/15 text-emerald-300'
                              : 'border-rose-500/30 bg-rose-500/15 text-rose-300'
                          }`}
                        >
                          {check.passed ? '통과' : '실패'}
                        </span>
                      </td>
                      <td className="px-4 py-3 font-mono text-xs text-slate-300">
                        {check.expected ?? '-'}
                      </td>
                      <td
                        className={`px-4 py-3 font-mono text-xs ${
                          check.passed ? 'text-slate-200' : 'font-semibold text-rose-300'
                        }`}
                      >
                        {check.actual ?? '-'}
                      </td>
                      <td className="px-4 py-3 text-right font-mono text-xs tabular-nums text-slate-200">
                        {check.mismatchCount.toLocaleString('ko-KR')}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>

            {verification.mismatches.length > 0 && (
              <div className="rounded-xl border border-rose-500/30 bg-rose-950/20 p-4">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <h3 className="text-sm font-semibold text-rose-300">
                    불일치 예시 ({verification.mismatches.length}건 표시)
                  </h3>
                  {verification.mismatchesTruncated && (
                    <span className="text-xs text-rose-400/80">
                      일부 예시만 표시되었습니다 (최대 100건 수집)
                    </span>
                  )}
                </div>
                <ul className="mt-3 space-y-2">
                  {verification.mismatches.map((item, idx) => (
                    <li
                      key={`${item.checkId}-${idx}`}
                      className="flex flex-wrap items-baseline gap-2 rounded-lg border border-rose-500/20 bg-slate-950/60 px-3 py-2 text-xs"
                    >
                      <span className="rounded bg-rose-500/15 px-1.5 py-0.5 font-mono text-rose-300">
                        {item.checkId}
                      </span>
                      <span className="text-slate-200">{item.detail}</span>
                    </li>
                  ))}
                </ul>
              </div>
            )}
          </div>
        ) : (
          <p className="mt-4 rounded-xl border border-slate-800 bg-slate-950/50 p-4 text-sm text-slate-400">
            아직 정합성 검증이 완료되지 않았습니다. 실험이 완료되면 검증 결과가 여기에 표시됩니다.
          </p>
        )}
      </section>

      {/* Time-Series Charts */}
      <section className="space-y-4">
        <div>
          <h2 className="text-lg font-semibold text-white">1초 단위 시계열 지표</h2>
          <p className="text-xs text-slate-400">
            총 {samples.length}초 구간의 처리량과 응답 지연 추이입니다. RAMP(0~9초) 및 장애 주입
            구간이 배경으로 표시됩니다.
          </p>
        </div>

        <div className="grid gap-4 lg:grid-cols-2">
          <SvgTimeSeriesChart
            title="처리량 추이"
            unit="req/s"
            samples={samples}
            series={tpsSeries}
          />
          <SvgTimeSeriesChart
            title="응답 지연 추이"
            unit="ms"
            samples={samples}
            series={latencySeries}
          />
        </div>
      </section>

      {/* Settings & Commit Hash Summary */}
      <section className="grid gap-6 lg:grid-cols-2">
        <div className="rounded-xl border border-slate-800 bg-slate-900/60 p-5">
          <h2 className="text-base font-semibold text-white">실험 설정 요약</h2>
          <div className="mt-4 space-y-4 text-sm">
            <div>
              <h3 className="text-xs font-medium uppercase tracking-wider text-slate-500">
                부하 설정
              </h3>
              <dl className="mt-2 grid grid-cols-2 gap-x-4 gap-y-2 text-xs">
                <dt className="text-slate-400">부하 모드</dt>
                <dd className="text-right font-mono text-slate-200">
                  {LOAD_MODE_LABELS[detail.settings.load.mode] ?? detail.settings.load.mode}
                </dd>
                <dt className="text-slate-400">부하 모양</dt>
                <dd className="text-right font-mono text-slate-200">
                  {LOAD_SHAPE_LABELS[detail.settings.load.shape] ?? detail.settings.load.shape}
                </dd>
                <dt className="text-slate-400">가상 사용자</dt>
                <dd className="text-right font-mono text-slate-200">
                  {detail.settings.load.virtualUsers.toLocaleString('ko-KR')} 명
                </dd>
                {detail.settings.load.requestsPerSecond !== undefined && (
                  <>
                    <dt className="text-slate-400">목표 RPS</dt>
                    <dd className="text-right font-mono text-slate-200">
                      {detail.settings.load.requestsPerSecond.toLocaleString('ko-KR')} req/s
                    </dd>
                  </>
                )}
                <dt className="text-slate-400">증가 / 유지 시간</dt>
                <dd className="text-right font-mono text-slate-200">
                  {detail.settings.load.rampSeconds}s / {detail.settings.load.holdSeconds}s
                </dd>
                <dt className="text-slate-400">요청 간격 (Think Time)</dt>
                <dd className="text-right font-mono text-slate-200">
                  {detail.settings.load.thinkTimeMillis} ms
                </dd>
              </dl>
            </div>

            <div className="border-t border-slate-800 pt-4">
              <h3 className="text-xs font-medium uppercase tracking-wider text-slate-500">
                시나리오 설정
              </h3>
              <dl className="mt-2 grid grid-cols-2 gap-x-4 gap-y-2 text-xs">
                {Object.entries(detail.settings.settings).map(([key, value]) => (
                  <div key={key} className="contents">
                    <dt className="font-mono text-slate-400">{key}</dt>
                    <dd className="text-right font-mono text-slate-200">{String(value)}</dd>
                  </div>
                ))}
              </dl>
            </div>

            {detail.faults && detail.faults.length > 0 && (
              <div className="border-t border-slate-800 pt-4">
                <h3 className="text-xs font-medium uppercase tracking-wider text-rose-400">
                  주입된 장애 조건
                </h3>
                <ul className="mt-2 space-y-2">
                  {detail.faults.map((fault, index) => (
                    <li
                      key={`${fault.target}-${index}`}
                      className="rounded-lg border border-rose-500/20 bg-rose-950/20 px-3 py-2 font-mono text-xs text-rose-200"
                    >
                      {fault.kind} @ {fault.target} ({fault.startAtSecond}s
                      {fault.durationSeconds !== undefined
                        ? ` ~ ${fault.startAtSecond + fault.durationSeconds}s`
                        : ' ~ 종료'}
                      {fault.latencyMillis !== undefined ? `, +${fault.latencyMillis}ms` : ''}
                      {fault.errorRatePercent !== undefined
                        ? `, 에러 ${fault.errorRatePercent}%`
                        : ''}
                      )
                    </li>
                  ))}
                </ul>
              </div>
            )}
          </div>
        </div>

        <div className="rounded-xl border border-slate-800 bg-slate-900/60 p-5">
          <div className="flex items-center gap-2">
            <GitCommitHorizontal className="h-4 w-4 text-indigo-400" />
            <h2 className="text-base font-semibold text-white">재현 정보 및 커밋 해시</h2>
          </div>

          <dl className="mt-4 grid grid-cols-2 gap-x-4 gap-y-2.5 text-xs">
            <dt className="text-slate-400">Manifest 버전</dt>
            <dd className="text-right font-mono text-slate-200">{detail.manifestVersion}</dd>
            <dt className="text-slate-400">Batch ID</dt>
            <dd className="truncate text-right font-mono text-slate-300">{detail.batchId}</dd>
            <dt className="text-slate-400">Batch Index</dt>
            <dd className="text-right font-mono text-slate-200">{detail.batchIndex ?? 0}</dd>
          </dl>

          <div className="mt-5 border-t border-slate-800 pt-4">
            <h3 className="text-xs font-medium uppercase tracking-wider text-slate-500">
              서비스 이미지 커밋
            </h3>
            {detail.commits && Object.keys(detail.commits).length > 0 ? (
              <div className="mt-2.5 space-y-2">
                {Object.entries(detail.commits).map(([service, hash]) => (
                  <div
                    key={service}
                    className="flex items-center justify-between rounded-lg border border-slate-800 bg-slate-950/60 px-3 py-2 text-xs"
                  >
                    <span className="font-mono text-slate-300">{service}</span>
                    <span className="rounded bg-slate-800 px-2 py-0.5 font-mono text-indigo-300">
                      {hash}
                    </span>
                  </div>
                ))}
              </div>
            ) : (
              <p className="mt-2 text-xs text-slate-500">기록된 커밋 정보가 없습니다.</p>
            )}
          </div>
        </div>
      </section>
    </div>
  );
}
