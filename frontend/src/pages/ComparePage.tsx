import {
  AlertTriangle,
  ArrowRight,
  Check,
  Copy,
  ExternalLink,
  GitCompareArrows,
  Star,
} from 'lucide-react';
import { useEffect, useMemo, useRef, useState } from 'react';
import { Link, useSearchParams } from 'react-router';
import { apiClient } from '../api/client';
import type { RunDetail, RunSummary, ScenarioSummary } from '../api/contract';
import { getMockRunMetrics } from '../api/mockDetails';
import { CompareMetricsChart } from '../components/CompareMetricsChart';
import { RunStateBadge } from '../components/RunStateBadge';

type ComparableRun = RunSummary &
  Partial<Pick<RunDetail, 'settings' | 'faults' | 'manifestVersion'>>;

interface MetricRowDef {
  id: string;
  label: string;
  unit: string;
  higherIsBetter: boolean;
  getValue: (run: ComparableRun) => number | undefined;
  format: (value: number) => string;
}

const METRIC_ROWS: ReadonlyArray<MetricRowDef> = [
  {
    id: 'avgSuccessTps',
    label: '성공 TPS',
    unit: 'req/s',
    higherIsBetter: true,
    getValue: (run) => run.summary?.avgSuccessTps,
    format: (v) => `${v.toLocaleString('ko-KR', { maximumFractionDigits: 1 })} req/s`,
  },
  {
    id: 'avgTps',
    label: '평균 TPS',
    unit: 'req/s',
    higherIsBetter: true,
    getValue: (run) => run.summary?.avgTps,
    format: (v) => `${v.toLocaleString('ko-KR', { maximumFractionDigits: 1 })} req/s`,
  },
  {
    id: 'p50',
    label: '지연 p50',
    unit: 'ms',
    higherIsBetter: false,
    getValue: (run) => run.summary?.latencyMillis?.p50,
    format: (v) => `${v.toLocaleString('ko-KR', { maximumFractionDigits: 1 })} ms`,
  },
  {
    id: 'p95',
    label: '지연 p95',
    unit: 'ms',
    higherIsBetter: false,
    getValue: (run) => run.summary?.latencyMillis?.p95,
    format: (v) => `${v.toLocaleString('ko-KR', { maximumFractionDigits: 1 })} ms`,
  },
  {
    id: 'p99',
    label: '지연 p99',
    unit: 'ms',
    higherIsBetter: false,
    getValue: (run) => run.summary?.latencyMillis?.p99,
    format: (v) => `${v.toLocaleString('ko-KR', { maximumFractionDigits: 1 })} ms`,
  },
  {
    id: 'errorRate',
    label: '에러율',
    unit: '%',
    higherIsBetter: false,
    getValue: (run) => run.summary?.errorRate,
    format: (v) => `${(v * 100).toFixed(2)}%`,
  },
  {
    id: 'rejectionRate',
    label: '거절율',
    unit: '%',
    higherIsBetter: false,
    getValue: (run) => run.summary?.rejectionRate,
    format: (v) => `${(v * 100).toFixed(2)}%`,
  },
  {
    id: 'contentionRate',
    label: '경합 실패율',
    unit: '%',
    higherIsBetter: false,
    getValue: (run) => run.summary?.contentionRate,
    format: (v) => `${(v * 100).toFixed(2)}%`,
  },
];

interface DeltaDisplay {
  text: string;
  tone: 'good' | 'bad' | 'neutral';
}

function computeDelta(
  current: number | undefined,
  baseline: number | undefined,
  higherIsBetter: boolean,
): DeltaDisplay | null {
  if (current === undefined || baseline === undefined) return null;

  if (baseline === 0) {
    if (current === 0) {
      return { text: '0.0%', tone: 'neutral' };
    }
    const isPositive = current > 0;
    const good = higherIsBetter ? isPositive : !isPositive;
    return {
      text: isPositive ? '+∞' : '-∞',
      tone: good ? 'good' : 'bad',
    };
  }

  const pct = ((current - baseline) / Math.abs(baseline)) * 100;
  if (Math.abs(pct) < 0.05) {
    return { text: '0.0%', tone: 'neutral' };
  }

  const sign = pct > 0 ? '+' : '';
  const good = higherIsBetter ? pct > 0 : pct < 0;
  return {
    text: `${sign}${pct.toFixed(1)}%`,
    tone: good ? 'good' : 'bad',
  };
}

function deltaToneClass(tone: DeltaDisplay['tone']): string {
  if (tone === 'good') {
    return 'border-emerald-500/30 bg-emerald-500/15 text-emerald-300';
  }
  if (tone === 'bad') {
    return 'border-rose-500/30 bg-rose-500/15 text-rose-300';
  }
  return 'border-slate-700 bg-slate-800/80 text-slate-400';
}

function detectConditionDifferences(runs: ComparableRun[]): string[] {
  if (runs.length < 2) return [];
  const diffs: string[] = [];

  const scenarioIds = new Set(runs.map((r) => r.scenarioId));
  if (scenarioIds.size > 1) {
    diffs.push(`시나리오가 다릅니다 (${Array.from(scenarioIds).join(', ')})`);
  }

  const axisIds = new Set(runs.map((r) => r.strategy.axisId));
  if (scenarioIds.size === 1 && axisIds.size > 1) {
    diffs.push(`비교 축이 다릅니다 (${Array.from(axisIds).join(', ')})`);
  }

  const runsWithSettings = runs.filter(
    (r): r is ComparableRun & { settings: NonNullable<ComparableRun['settings']> } =>
      r.settings !== undefined,
  );
  if (runsWithSettings.length >= 2) {
    const loadModes = new Set(runsWithSettings.map((r) => r.settings.load.mode));
    if (loadModes.size > 1) {
      diffs.push(`부하 방식이 다릅니다 (${Array.from(loadModes).join(', ')})`);
    }

    const loadShapes = new Set(runsWithSettings.map((r) => r.settings.load.shape));
    if (loadShapes.size > 1) {
      diffs.push(`부하 모양이 다릅니다 (${Array.from(loadShapes).join(', ')})`);
    }

    const loadSignatures = new Set(
      runsWithSettings.map((r) => {
        const l = r.settings.load;
        return `${l.requestsPerSecond ?? '-'}/${l.virtualUsers}/${l.rampSeconds}/${l.holdSeconds}/${l.thinkTimeMillis}`;
      }),
    );
    if (loadSignatures.size > 1) {
      diffs.push('공통 부하 수치(RPS, VU, 증가/지속 시간, 요청 간격)가 다릅니다');
    }

    const scenarioSettingSignatures = new Set(
      runsWithSettings.map((r) => JSON.stringify(r.settings.settings)),
    );
    if (scenarioIds.size === 1 && scenarioSettingSignatures.size > 1) {
      diffs.push('시나리오별 세부 설정 값이 다릅니다');
    }
  }

  const faultSignatures = new Set(runs.map((r) => JSON.stringify(r.faults ?? [])));
  if (faultSignatures.size > 1) {
    diffs.push('주입된 장애 조건이 서로 다릅니다');
  }

  return diffs;
}

function formatTime(iso: string): string {
  return new Date(iso).toLocaleString('ko-KR', {
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
  });
}

function shortId(runId: string): string {
  return runId.length > 8 ? runId.slice(-8) : runId;
}

export function ComparePage() {
  const [searchParams] = useSearchParams();
  const rawIdsParam = searchParams.get('ids');

  const [runs, setRuns] = useState<ComparableRun[]>([]);
  const [scenarioMap, setScenarioMap] = useState<Record<string, ScenarioSummary>>({});
  const [loading, setLoading] = useState(true);
  const [isDefaultSelection, setIsDefaultSelection] = useState(false);
  const [baselineId, setBaselineId] = useState<string>('');
  const [copied, setCopied] = useState(false);

  const copyTimerRef = useRef<number | null>(null);

  useEffect(() => {
    return () => {
      if (copyTimerRef.current !== null) {
        window.clearTimeout(copyTimerRef.current);
      }
    };
  }, []);

  useEffect(() => {
    let cancelled = false;

    async function load() {
      setLoading(true);

      const parsedIds = rawIdsParam
        ? Array.from(
            new Set(
              rawIdsParam
                .split(',')
                .map((id) => id.trim())
                .filter((id) => id.length > 0),
            ),
          ).slice(0, 4)
        : [];

      const scenariosPromise = apiClient.listScenarios();

      let loadedRuns: ComparableRun[] = [];
      let usedDefault = false;

      if (parsedIds.length > 0) {
        const fetched = await Promise.all(parsedIds.map((id) => apiClient.getRun(id)));
        loadedRuns = fetched.filter((r): r is ComparableRun => r !== null);
      } else {
        usedDefault = true;
        const page = await apiClient.listRuns(0);
        const completed = page.items.filter((r) => r.state === 'COMPLETED');
        loadedRuns = (
          completed.length >= 2 ? completed : page.items.filter((r) => r.summary)
        ).slice(0, 2);
      }

      const scenarios = await scenariosPromise;
      if (cancelled) return;

      const map: Record<string, ScenarioSummary> = {};
      for (const s of scenarios) {
        map[s.scenarioId] = s;
      }

      setScenarioMap(map);
      setRuns(loadedRuns);
      setIsDefaultSelection(usedDefault);
      setBaselineId(loadedRuns[0]?.runId ?? '');
      setLoading(false);
    }

    void load();
    return () => {
      cancelled = true;
    };
  }, [rawIdsParam]);

  const baselineRun = useMemo(
    () => runs.find((r) => r.runId === baselineId) ?? runs[0],
    [runs, baselineId],
  );

  const conditionDiffs = useMemo(() => detectConditionDifferences(runs), [runs]);

  const compareSeries = useMemo(
    () =>
      runs.map((run, idx) => ({
        runId: run.runId,
        label: `#${idx + 1} ${run.strategy.strategyId}`,
        samples: getMockRunMetrics(run.runId),
      })),
    [runs],
  );

  async function handleCopyUrl() {
    try {
      await navigator.clipboard.writeText(window.location.href);
      setCopied(true);
      if (copyTimerRef.current !== null) {
        window.clearTimeout(copyTimerRef.current);
      }
      copyTimerRef.current = window.setTimeout(() => {
        setCopied(false);
      }, 2000);
    } catch {
      setCopied(false);
    }
  }

  if (loading) {
    return (
      <div className="mx-auto max-w-6xl animate-pulse space-y-6">
        <div className="h-20 rounded-xl bg-slate-900" />
        <div className="grid gap-4 md:grid-cols-2">
          <div className="h-36 rounded-xl bg-slate-900" />
          <div className="h-36 rounded-xl bg-slate-900" />
        </div>
        <div className="h-80 rounded-xl bg-slate-900" />
      </div>
    );
  }

  return (
    <div className="mx-auto max-w-6xl space-y-6">
      {/* Top Bar */}
      <div className="flex flex-col justify-between gap-4 sm:flex-row sm:items-end">
        <div>
          <span className="inline-flex items-center rounded-md border border-indigo-500/30 bg-indigo-500/10 px-2 py-0.5 font-mono text-xs text-indigo-300">
            S-07 · RUN COMPARISON
          </span>
          <h1 className="mt-2 text-2xl font-semibold tracking-tight text-white">실행 비교</h1>
          <p className="mt-1 text-sm text-slate-400">
            {isDefaultSelection
              ? '비교 대상 ID가 지정되지 않아 최근 완료된 실험 2건을 기본으로 표시합니다.'
              : `선택한 실험 ${runs.length}건의 핵심 지표를 기준 실험 대비 변화율로 비교합니다.`}
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <Link
            to="/runs"
            className="inline-flex items-center gap-1.5 rounded-lg border border-slate-800 bg-slate-900 px-3 py-2 text-xs font-medium text-slate-300 transition hover:border-slate-700 hover:text-white"
          >
            실행 이력
            <ArrowRight className="h-3.5 w-3.5" />
          </Link>
          <button
            type="button"
            onClick={() => void handleCopyUrl()}
            className={`inline-flex items-center gap-1.5 rounded-lg px-3.5 py-2 text-xs font-medium transition ${
              copied
                ? 'border border-emerald-500/40 bg-emerald-500/15 text-emerald-300'
                : 'bg-indigo-500 text-white hover:bg-indigo-400'
            }`}
          >
            {copied ? (
              <>
                <Check className="h-3.5 w-3.5" />
                비교 URL 복사됨
              </>
            ) : (
              <>
                <Copy className="h-3.5 w-3.5" />
                비교 URL 복사
              </>
            )}
          </button>
        </div>
      </div>

      {/* Empty / < 2 runs guide */}
      {runs.length < 2 ? (
        <section className="rounded-2xl border border-slate-800 bg-slate-900/60 p-8 text-center">
          <div className="mx-auto flex h-12 w-12 items-center justify-center rounded-xl border border-slate-800 bg-slate-950 text-indigo-400">
            <GitCompareArrows className="h-6 w-6" />
          </div>
          <h2 className="mt-4 text-lg font-semibold text-white">
            비교할 실험을 2개 이상 선택해 주세요
          </h2>
          <p className="mx-auto mt-2 max-w-md text-sm text-slate-400">
            현재 불러온 실험이 {runs.length}건입니다. 실행 이력 화면에서 같은 시나리오의 실험
            2~4개를 선택해 나란히 비교할 수 있습니다.
          </p>
          <Link
            to="/runs"
            className="mt-6 inline-flex items-center gap-2 rounded-lg bg-indigo-500 px-4 py-2.5 text-sm font-medium text-white transition hover:bg-indigo-400"
          >
            실행 이력에서 실험 선택하기
            <ArrowRight className="h-4 w-4" />
          </Link>
        </section>
      ) : (
        <>
          {/* Condition Difference Warning Banner */}
          {conditionDiffs.length > 0 && (
            <section
              role="alert"
              className="rounded-xl border border-amber-500/40 bg-amber-500/10 p-4"
            >
              <div className="flex items-start gap-3">
                <AlertTriangle className="mt-0.5 h-5 w-5 shrink-0 text-amber-400" />
                <div className="space-y-1.5">
                  <h2 className="text-sm font-semibold text-amber-200">조건이 다른 실험</h2>
                  <p className="text-xs text-amber-200/80">
                    비교 중인 실험 사이에 시나리오 또는 실행 조건 차이가 감지되었습니다. 수치 해석
                    시 주의해 주세요.
                  </p>
                  <ul className="list-disc space-y-0.5 pl-4 text-xs text-amber-100/90">
                    {conditionDiffs.map((reason) => (
                      <li key={reason}>{reason}</li>
                    ))}
                  </ul>
                </div>
              </div>
            </section>
          )}

          {/* Side-by-side Run Cards (2~4 runs) */}
          <section
            className={`grid gap-4 ${
              runs.length === 2
                ? 'md:grid-cols-2'
                : runs.length === 3
                  ? 'md:grid-cols-3'
                  : 'md:grid-cols-2 lg:grid-cols-4'
            }`}
          >
            {runs.map((run, index) => {
              const isBaseline = baselineRun?.runId === run.runId;
              const scenarioName = scenarioMap[run.scenarioId]?.name ?? run.scenarioId;

              return (
                <div
                  key={run.runId}
                  className={`flex flex-col justify-between rounded-xl border p-4 transition ${
                    isBaseline
                      ? 'border-indigo-500/60 bg-indigo-500/10'
                      : 'border-slate-800 bg-slate-900/60'
                  }`}
                >
                  <div>
                    <div className="flex items-center justify-between gap-2">
                      <span className="font-mono text-xs text-slate-400">
                        #{index + 1} · {shortId(run.runId)}
                      </span>
                      <RunStateBadge state={run.state} />
                    </div>

                    <h3 className="mt-2.5 text-sm font-semibold text-white">{scenarioName}</h3>
                    <div className="mt-1 flex flex-wrap items-center gap-1.5">
                      <span className="rounded bg-slate-800 px-1.5 py-0.5 font-mono text-[11px] text-indigo-300">
                        {run.strategy.strategyId}
                      </span>
                      <span className="text-[11px] text-slate-500">축: {run.strategy.axisId}</span>
                    </div>

                    <dl className="mt-3 space-y-1 text-xs text-slate-400">
                      <div className="flex justify-between">
                        <dt>실행자</dt>
                        <dd className="text-slate-200">{run.requestedBy}</dd>
                      </div>
                      <div className="flex justify-between">
                        <dt>요청 시각</dt>
                        <dd className="tabular-nums text-slate-300">{formatTime(run.createdAt)}</dd>
                      </div>
                      {run.settings && (
                        <div className="flex justify-between">
                          <dt>부하 방식</dt>
                          <dd className="font-mono text-slate-300">{run.settings.load.mode}</dd>
                        </div>
                      )}
                    </dl>
                  </div>

                  <div className="mt-4 flex items-center justify-between gap-2 border-t border-slate-800/80 pt-3">
                    <button
                      type="button"
                      onClick={() => setBaselineId(run.runId)}
                      className={`inline-flex items-center gap-1 rounded-md px-2.5 py-1 text-xs font-medium transition ${
                        isBaseline
                          ? 'bg-indigo-500 text-white'
                          : 'border border-slate-700 bg-slate-900 text-slate-300 hover:border-indigo-500/50 hover:text-indigo-200'
                      }`}
                    >
                      <Star className="h-3 w-3" />
                      {isBaseline ? '기준 실험' : '기준으로 설정'}
                    </button>

                    <Link
                      to={`/runs/${run.runId}`}
                      className="inline-flex items-center gap-1 text-xs text-slate-400 transition hover:text-indigo-300"
                    >
                      상세
                      <ExternalLink className="h-3 w-3" />
                    </Link>
                  </div>
                </div>
              );
            })}
          </section>

          {/* Summary Metrics Comparison Table */}
          <section className="overflow-hidden rounded-xl border border-slate-800 bg-slate-900/60">
            <div className="flex flex-col justify-between gap-3 border-b border-slate-800 px-5 py-4 sm:flex-row sm:items-center">
              <div>
                <h2 className="text-base font-semibold text-white">요약 지표 비교</h2>
                <p className="mt-0.5 text-xs text-slate-400">
                  기준 실험 대비 개선은 초록색, 악화는 빨간색 변화율(%)로 표시됩니다.
                </p>
              </div>

              <div className="flex items-center gap-2">
                <label
                  htmlFor="baseline-select"
                  className="text-xs font-medium whitespace-nowrap text-slate-400"
                >
                  기준 실험:
                </label>
                <select
                  id="baseline-select"
                  value={baselineRun?.runId ?? ''}
                  onChange={(e) => setBaselineId(e.target.value)}
                  className="rounded-lg border border-slate-700 bg-slate-950 px-3 py-1.5 text-xs font-medium text-white focus:border-indigo-500 focus:outline-none"
                >
                  {runs.map((run, idx) => (
                    <option key={run.runId} value={run.runId}>
                      #{idx + 1} {run.scenarioId} / {run.strategy.strategyId} ({shortId(run.runId)})
                    </option>
                  ))}
                </select>
              </div>
            </div>

            <div className="overflow-x-auto">
              <table className="w-full min-w-[680px] border-collapse text-left text-sm">
                <thead>
                  <tr className="border-b border-slate-800 bg-slate-950/50 text-xs font-medium text-slate-400">
                    <th className="px-5 py-3">지표</th>
                    {runs.map((run, idx) => {
                      const isBaseline = baselineRun?.runId === run.runId;
                      return (
                        <th key={run.runId} className="px-4 py-3 text-right">
                          <div className="inline-flex flex-col items-end gap-0.5">
                            <div className="flex items-center gap-1.5">
                              <span className="font-semibold text-slate-200">
                                #{idx + 1} {run.strategy.strategyId}
                              </span>
                              {isBaseline && (
                                <span className="rounded bg-indigo-500/20 px-1.5 py-0.5 text-[10px] font-medium text-indigo-300">
                                  기준
                                </span>
                              )}
                            </div>
                            <span className="font-mono text-[11px] font-normal text-slate-500">
                              {run.scenarioId} · {shortId(run.runId)}
                            </span>
                          </div>
                        </th>
                      );
                    })}
                  </tr>
                </thead>
                <tbody className="divide-y divide-slate-800/70">
                  {METRIC_ROWS.map((metric) => {
                    const baselineVal = baselineRun ? metric.getValue(baselineRun) : undefined;

                    return (
                      <tr key={metric.id} className="transition hover:bg-slate-800/30">
                        <td className="px-5 py-3.5">
                          <div className="font-medium text-slate-200">{metric.label}</div>
                          <div className="text-[11px] text-slate-500">
                            {metric.higherIsBetter ? '높을수록 유리' : '낮을수록 유리'} (
                            {metric.unit})
                          </div>
                        </td>

                        {runs.map((run) => {
                          const isBaseline = baselineRun?.runId === run.runId;
                          const val = metric.getValue(run);
                          const delta = isBaseline
                            ? null
                            : computeDelta(val, baselineVal, metric.higherIsBetter);

                          return (
                            <td key={run.runId} className="px-4 py-3.5 text-right">
                              <div className="font-mono text-sm font-medium tabular-nums text-slate-100">
                                {val !== undefined ? metric.format(val) : '-'}
                              </div>
                              <div className="mt-1 flex justify-end">
                                {isBaseline ? (
                                  <span className="rounded border border-indigo-500/30 bg-indigo-500/10 px-1.5 py-0.5 font-mono text-[10px] text-indigo-300">
                                    기준
                                  </span>
                                ) : delta ? (
                                  <span
                                    className={`rounded border px-1.5 py-0.5 font-mono text-[11px] font-medium tabular-nums ${deltaToneClass(
                                      delta.tone,
                                    )}`}
                                  >
                                    {delta.text}
                                  </span>
                                ) : (
                                  <span className="font-mono text-[11px] text-slate-600">-</span>
                                )}
                              </div>
                            </td>
                          );
                        })}
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
          </section>

          <CompareMetricsChart series={compareSeries} />
        </>
      )}
    </div>
  );
}
