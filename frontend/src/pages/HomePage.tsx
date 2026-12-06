import {
  Activity,
  ArrowRight,
  CheckCircle2,
  Clock,
  Layers,
  Play,
  SlidersHorizontal,
} from 'lucide-react';
import { useEffect, useState } from 'react';
import { Link } from 'react-router';
import { apiClient } from '../api/client';
import type { RunSummary, ScenarioSummary } from '../api/contract';
import { RunStateBadge } from '../components/RunStateBadge';

function formatPercent(rate?: number): string {
  if (rate === undefined) return '-';
  return `${(rate * 100).toFixed(2)}%`;
}

function formatNumber(value?: number, digits = 1): string {
  if (value === undefined) return '-';
  return value.toLocaleString('ko-KR', { maximumFractionDigits: digits });
}

function formatTime(iso: string): string {
  return new Date(iso).toLocaleString('ko-KR', {
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
  });
}

export function HomePage() {
  const [scenarios, setScenarios] = useState<ScenarioSummary[]>([]);
  const [runs, setRuns] = useState<RunSummary[]>([]);
  const [loading, setLoading] = useState(true);

  useEffect(() => {
    let cancelled = false;
    async function load() {
      const [scenarioList, runPage] = await Promise.all([
        apiClient.listScenarios(),
        apiClient.listRuns(0),
      ]);
      if (cancelled) return;
      setScenarios(scenarioList);
      setRuns(runPage.items);
      setLoading(false);
    }
    void load();
    return () => {
      cancelled = true;
    };
  }, []);

  const activeRuns = runs.filter(
    (r) => r.state === 'RUNNING' || r.state === 'PREPARING' || r.state === 'VERIFYING',
  );
  const queuedRuns = runs.filter((r) => r.state === 'QUEUED');
  const completedRuns = runs.filter((r) => r.state === 'COMPLETED');
  const availableScenarios = scenarios.filter((s) => s.available);

  if (loading) {
    return (
      <div className="mx-auto max-w-6xl space-y-6">
        <div className="h-24 animate-pulse rounded-2xl bg-slate-900" />
        <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
          {[0, 1, 2, 3].map((i) => (
            <div key={i} className="h-28 animate-pulse rounded-xl bg-slate-900" />
          ))}
        </div>
      </div>
    );
  }

  return (
    <div className="mx-auto max-w-6xl space-y-8">
      <section className="flex flex-col justify-between gap-4 rounded-2xl border border-slate-800/90 bg-gradient-to-br from-slate-900 via-slate-900 to-indigo-950/40 p-6 sm:flex-row sm:items-center">
        <div>
          <span className="inline-flex items-center rounded-md border border-indigo-500/30 bg-indigo-500/10 px-2 py-0.5 font-mono text-xs text-indigo-300">
            S-01 · DASHBOARD
          </span>
          <h1 className="mt-2 text-2xl font-semibold tracking-tight text-white">
            Traffic Lab 대시보드
          </h1>
          <p className="mt-1 text-sm text-slate-400">
            대용량 트래픽 시나리오를 실행하고 전략별 처리량·지연·정합성을 비교합니다.
          </p>
        </div>

        <Link
          to="/scenarios/ticketing/new"
          className="inline-flex shrink-0 items-center justify-center gap-2 rounded-lg bg-indigo-500 px-4 py-2.5 text-sm font-medium text-white shadow-sm transition hover:bg-indigo-400"
        >
          <SlidersHorizontal className="h-4 w-4" />
          새 실험 설정
        </Link>
      </section>

      <section className="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
        <div className="rounded-xl border border-slate-800 bg-slate-900/60 p-5">
          <div className="flex items-center justify-between text-xs font-medium text-slate-400">
            <span>실행 중 실험</span>
            <Activity className="h-4 w-4 text-indigo-400" />
          </div>
          <p className="mt-3 text-3xl font-semibold tabular-nums text-white">{activeRuns.length}</p>
          <p className="mt-1 text-xs text-slate-500">동시 실행 상한 1건 (간섭 방지)</p>
        </div>

        <div className="rounded-xl border border-slate-800 bg-slate-900/60 p-5">
          <div className="flex items-center justify-between text-xs font-medium text-slate-400">
            <span>대기열</span>
            <Clock className="h-4 w-4 text-amber-400" />
          </div>
          <p className="mt-3 text-3xl font-semibold tabular-nums text-white">{queuedRuns.length}</p>
          <p className="mt-1 text-xs text-slate-500">실행자당 최대 3건 대기 가능</p>
        </div>

        <div className="rounded-xl border border-slate-800 bg-slate-900/60 p-5">
          <div className="flex items-center justify-between text-xs font-medium text-slate-400">
            <span>실행 가능 시나리오</span>
            <Layers className="h-4 w-4 text-sky-400" />
          </div>
          <p className="mt-3 text-3xl font-semibold tabular-nums text-white">
            {availableScenarios.length}
            <span className="text-base font-normal text-slate-500"> / {scenarios.length}</span>
          </p>
          <p className="mt-1 text-xs text-slate-500">대상 서비스 기동 기준</p>
        </div>

        <div className="rounded-xl border border-slate-800 bg-slate-900/60 p-5">
          <div className="flex items-center justify-between text-xs font-medium text-slate-400">
            <span>완료된 실험</span>
            <CheckCircle2 className="h-4 w-4 text-emerald-400" />
          </div>
          <p className="mt-3 text-3xl font-semibold tabular-nums text-white">
            {completedRuns.length}
          </p>
          <p className="mt-1 text-xs text-slate-500">최근 이력 기준</p>
        </div>
      </section>

      <section className="space-y-4">
        <div className="flex items-center justify-between">
          <div>
            <h2 className="text-lg font-semibold text-white">시나리오</h2>
            <p className="text-xs text-slate-400">
              각 시나리오의 전략과 부하 조건을 설정하거나 대표 녹화를 재생할 수 있습니다.
            </p>
          </div>
        </div>

        <div className="grid gap-4 md:grid-cols-3">
          {scenarios.map((scenario) => (
            <div
              key={scenario.scenarioId}
              className="flex flex-col justify-between rounded-xl border border-slate-800 bg-slate-900/60 p-5 transition hover:border-slate-700"
            >
              <div>
                <div className="flex items-center justify-between gap-2">
                  <span className="rounded-md bg-slate-800 px-2 py-0.5 text-xs font-medium text-slate-300">
                    {scenario.problemType}
                  </span>
                  <span
                    className={`inline-flex items-center gap-1.5 text-xs font-medium ${
                      scenario.available ? 'text-emerald-400' : 'text-slate-500'
                    }`}
                  >
                    <span
                      className={`h-1.5 w-1.5 rounded-full ${
                        scenario.available ? 'bg-emerald-400' : 'bg-slate-600'
                      }`}
                    />
                    {scenario.available ? '실행 가능' : '서비스 중지'}
                  </span>
                </div>

                <h3 className="mt-3 text-base font-semibold text-white">{scenario.name}</h3>
                <p className="mt-1.5 text-sm leading-relaxed text-slate-400">{scenario.summary}</p>
                <p className="mt-3 text-xs text-slate-500">전략 {scenario.strategyCount}종 제공</p>
              </div>

              <div className="mt-5 flex items-center gap-2 border-t border-slate-800/80 pt-4">
                <Link
                  to={`/scenarios/${scenario.scenarioId}/new`}
                  className="inline-flex flex-1 items-center justify-center gap-1.5 rounded-lg bg-indigo-500/15 px-3 py-2 text-xs font-medium text-indigo-300 ring-1 ring-indigo-500/30 transition hover:bg-indigo-500/25"
                >
                  <SlidersHorizontal className="h-3.5 w-3.5" />
                  실험 설정
                </Link>
                <Link
                  to={`/scenarios/${scenario.scenarioId}`}
                  className="inline-flex items-center justify-center rounded-lg border border-slate-800 px-3 py-2 text-xs font-medium text-slate-300 transition hover:border-slate-700 hover:text-white"
                >
                  상세
                </Link>
                <Link
                  to={`/replays/${scenario.scenarioId}-featured`}
                  title="대표 녹화 재생"
                  className="inline-flex items-center justify-center rounded-lg border border-slate-800 p-2 text-slate-400 transition hover:border-slate-700 hover:text-white"
                >
                  <Play className="h-3.5 w-3.5" />
                </Link>
              </div>
            </div>
          ))}
        </div>
      </section>

      <section className="space-y-4">
        <div className="flex items-center justify-between">
          <div>
            <h2 className="text-lg font-semibold text-white">최근 실행 이력</h2>
            <p className="text-xs text-slate-400">
              진행 중이거나 최근 완료된 실험의 핵심 지표입니다.
            </p>
          </div>
          <Link
            to="/runs"
            className="inline-flex items-center gap-1 text-xs font-medium text-indigo-400 transition hover:text-indigo-300"
          >
            전체 이력 보기
            <ArrowRight className="h-3.5 w-3.5" />
          </Link>
        </div>

        <div className="overflow-x-auto rounded-xl border border-slate-800 bg-slate-900/60">
          <table className="w-full min-w-[720px] border-collapse text-left text-sm">
            <thead>
              <tr className="border-b border-slate-800 text-xs font-medium text-slate-400">
                <th className="px-4 py-3">상태</th>
                <th className="px-4 py-3">시나리오 / 전략</th>
                <th className="px-4 py-3 text-right">성공 TPS</th>
                <th className="px-4 py-3 text-right">지연 p99</th>
                <th className="px-4 py-3 text-right">에러율</th>
                <th className="px-4 py-3">실행자</th>
                <th className="px-4 py-3 text-right">요청 시각</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-800/70">
              {runs.map((run) => {
                const isLive =
                  run.state === 'QUEUED' ||
                  run.state === 'PREPARING' ||
                  run.state === 'RUNNING' ||
                  run.state === 'VERIFYING';
                const targetUrl = isLive ? `/runs/${run.runId}/monitor` : `/runs/${run.runId}`;

                return (
                  <tr key={run.runId} className="transition hover:bg-slate-800/40">
                    <td className="px-4 py-3">
                      <div className="flex items-center gap-2">
                        <RunStateBadge state={run.state} />
                        {run.state === 'QUEUED' && run.queuePosition !== undefined && (
                          <span className="text-xs text-slate-500">#{run.queuePosition}</span>
                        )}
                      </div>
                    </td>
                    <td className="px-4 py-3">
                      <Link to={targetUrl} className="group block">
                        <span className="font-medium text-slate-100 group-hover:text-indigo-300">
                          {run.scenarioId}
                        </span>
                        <span className="ml-2 rounded bg-slate-800 px-1.5 py-0.5 font-mono text-xs text-slate-400">
                          {run.strategy.strategyId}
                        </span>
                      </Link>
                    </td>
                    <td className="px-4 py-3 text-right font-mono tabular-nums text-slate-200">
                      {formatNumber(run.summary?.avgSuccessTps)}
                    </td>
                    <td className="px-4 py-3 text-right font-mono tabular-nums text-slate-200">
                      {run.summary?.latencyMillis?.p99 !== undefined
                        ? `${run.summary.latencyMillis.p99} ms`
                        : '-'}
                    </td>
                    <td className="px-4 py-3 text-right font-mono tabular-nums text-slate-200">
                      {formatPercent(run.summary?.errorRate)}
                    </td>
                    <td className="px-4 py-3 text-slate-400">{run.requestedBy}</td>
                    <td className="px-4 py-3 text-right text-xs tabular-nums text-slate-400">
                      {formatTime(run.createdAt)}
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      </section>
    </div>
  );
}
