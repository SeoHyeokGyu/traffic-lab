import {
  AlertTriangle,
  ArrowLeft,
  BarChart3,
  CheckCircle2,
  GitBranch,
  Play,
  ShieldCheck,
  SlidersHorizontal,
  XCircle,
} from 'lucide-react';
import { useEffect, useState } from 'react';
import { Link, useParams } from 'react-router';
import { apiClient } from '../api/client';
import type { ScenarioDetail } from '../api/contract';
import { SubscriptionTestPanel } from '../components/SubscriptionTestPanel';

const LOAD_SHAPE_LABELS: Record<string, string> = {
  RAMP_HOLD: '점진 증가 후 유지 (RAMP_HOLD)',
  DEADLINE_SURGE: '마감 직전 폭주 (DEADLINE_SURGE)',
};

function formatDateTime(iso: string): string {
  return new Date(iso).toLocaleString('ko-KR', {
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
  });
}

export function ScenarioDetailPage() {
  const { scenarioId } = useParams<{ scenarioId: string }>();
  const [detail, setDetail] = useState<ScenarioDetail | null>(null);
  const [loading, setLoading] = useState(true);

  useEffect(() => {
    let cancelled = false;
    async function load() {
      if (!scenarioId) {
        setDetail(null);
        setLoading(false);
        return;
      }
      setLoading(true);
      const result = await apiClient.getScenario(scenarioId);
      if (cancelled) return;
      setDetail(result);
      setLoading(false);
    }
    void load();
    return () => {
      cancelled = true;
    };
  }, [scenarioId]);

  if (loading) {
    return (
      <div className="mx-auto max-w-6xl space-y-6">
        <div className="h-32 animate-pulse rounded-2xl bg-slate-900" />
        <div className="h-64 animate-pulse rounded-xl bg-slate-900" />
        <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
          {[0, 1, 2, 3].map((i) => (
            <div key={i} className="h-28 animate-pulse rounded-xl bg-slate-900" />
          ))}
        </div>
      </div>
    );
  }

  if (!detail) {
    return (
      <div className="mx-auto max-w-3xl rounded-2xl border border-slate-800 bg-slate-900/60 p-8 text-center">
        <XCircle className="mx-auto h-10 w-10 text-rose-400" />
        <h1 className="mt-4 text-xl font-semibold text-white">시나리오를 찾을 수 없습니다</h1>
        <p className="mt-2 text-sm text-slate-400">
          요청한 시나리오 ID(<span className="font-mono text-slate-300">{scenarioId ?? '-'}</span>
          )가 등록되어 있지 않습니다.
        </p>
        <Link
          to="/"
          className="mt-6 inline-flex items-center gap-2 rounded-lg bg-slate-800 px-4 py-2 text-sm font-medium text-slate-200 transition hover:bg-slate-700"
        >
          <ArrowLeft className="h-4 w-4" />
          대시보드로 돌아가기
        </Link>
      </div>
    );
  }

  const { manifest, available, manifestFetchedAt } = detail;

  const responseClassCards = [
    {
      key: 'success',
      title: '성공 (Success)',
      description: manifest.responseClasses.success,
      accent: 'border-emerald-500/30 bg-emerald-500/10 text-emerald-300',
      dot: 'bg-emerald-400',
    },
    {
      key: 'rejected',
      title: '거절 (Rejected)',
      description: manifest.responseClasses.rejected,
      accent: 'border-amber-500/30 bg-amber-500/10 text-amber-300',
      dot: 'bg-amber-400',
    },
    {
      key: 'contention',
      title: '경합 실패 (Contention)',
      description: manifest.responseClasses.contention,
      accent: 'border-sky-500/30 bg-sky-500/10 text-sky-300',
      dot: 'bg-sky-400',
    },
    {
      key: 'failure',
      title: '실패 (Failure)',
      description: manifest.responseClasses.failure,
      accent: 'border-rose-500/30 bg-rose-500/10 text-rose-300',
      dot: 'bg-rose-400',
    },
  ];

  return (
    <div className="mx-auto max-w-6xl space-y-8">
      <div>
        <Link
          to="/"
          className="inline-flex items-center gap-1.5 text-xs font-medium text-slate-400 transition hover:text-slate-200"
        >
          <ArrowLeft className="h-3.5 w-3.5" />
          대시보드로 돌아가기
        </Link>
      </div>

      {/* Header & Problem Overview */}
      <section className="rounded-2xl border border-slate-800/90 bg-gradient-to-br from-slate-900 via-slate-900 to-indigo-950/35 p-6">
        <div className="flex flex-col justify-between gap-6 lg:flex-row lg:items-start">
          <div className="space-y-3">
            <div className="flex flex-wrap items-center gap-2">
              <span className="inline-flex items-center rounded-md border border-indigo-500/30 bg-indigo-500/10 px-2 py-0.5 font-mono text-xs text-indigo-300">
                S-02 · SCENARIO DETAIL
              </span>
              <span className="rounded-md bg-slate-800 px-2 py-0.5 text-xs font-medium text-slate-300">
                {manifest.problemType}
              </span>
              <span
                className={`inline-flex items-center gap-1.5 rounded-full border px-2.5 py-0.5 text-xs font-medium ${
                  available
                    ? 'border-emerald-500/30 bg-emerald-500/15 text-emerald-300'
                    : 'border-slate-700 bg-slate-800 text-slate-400'
                }`}
              >
                <span
                  className={`h-1.5 w-1.5 rounded-full ${
                    available ? 'bg-emerald-400' : 'bg-slate-500'
                  }`}
                />
                {available ? '실행 가능' : '서비스 중지'}
              </span>
            </div>

            <div>
              <h1 className="text-2xl font-semibold tracking-tight text-white">{manifest.name}</h1>
              <p className="mt-1.5 text-sm text-slate-300">{manifest.summary}</p>
            </div>

            <p className="max-w-3xl text-sm leading-relaxed text-slate-400">
              {manifest.description}
            </p>

            <div className="flex flex-wrap items-center gap-4 pt-1 text-xs text-slate-500">
              <span>
                Manifest <span className="font-mono text-slate-300">v{manifest.version}</span>
              </span>
              <span>
                계약 <span className="font-mono text-slate-300">{manifest.contractVersion}</span>
              </span>
              <span>최근 동기화 {formatDateTime(manifestFetchedAt)}</span>
              <span>
                허용 부하 모양:{' '}
                <span className="text-slate-300">
                  {manifest.loadShapes.map((shape) => LOAD_SHAPE_LABELS[shape] ?? shape).join(', ')}
                </span>
              </span>
              {manifest.postprocess.supported && (
                <span className="rounded bg-violet-500/15 px-2 py-0.5 text-violet-300">
                  후처리 배치 포함
                </span>
              )}
            </div>
          </div>

          <div className="flex shrink-0 flex-wrap items-center gap-2.5">
            <Link
              to={`/scenarios/${manifest.scenarioId}/new`}
              className={`inline-flex items-center justify-center gap-2 rounded-lg px-4 py-2.5 text-sm font-medium shadow-sm transition ${
                available
                  ? 'bg-indigo-500 text-white hover:bg-indigo-400'
                  : 'border border-slate-700 bg-slate-800 text-slate-300 hover:bg-slate-700'
              }`}
            >
              <SlidersHorizontal className="h-4 w-4" />새 실험 설정
            </Link>
            <Link
              to={`/replays/${manifest.scenarioId}-featured`}
              className="inline-flex items-center justify-center gap-2 rounded-lg border border-slate-700 bg-slate-900 px-3.5 py-2.5 text-sm font-medium text-slate-200 transition hover:border-slate-600 hover:text-white"
            >
              <Play className="h-4 w-4 text-indigo-400" />
              대표 녹화
            </Link>
          </div>
        </div>
      </section>

      {/* Comparison Axes & Strategies */}
      <section className="space-y-4">
        <div className="flex items-center gap-2">
          <GitBranch className="h-5 w-5 text-indigo-400" />
          <div>
            <h2 className="text-lg font-semibold text-white">비교 축 및 전략</h2>
            <p className="text-xs text-slate-400">
              한 실험은 한 축의 전략 하나를 선택하며, 다른 축은 기본 고정 전략으로 유지됩니다.
            </p>
          </div>
        </div>

        <div className="space-y-5">
          {manifest.axes.map((axis) => (
            <div
              key={axis.id}
              className="overflow-hidden rounded-xl border border-slate-800 bg-slate-900/60"
            >
              <div className="flex flex-wrap items-center justify-between gap-2 border-b border-slate-800 bg-slate-900/90 px-4 py-3">
                <div className="flex items-center gap-2">
                  <h3 className="text-sm font-semibold text-white">{axis.name}</h3>
                  <span className="rounded bg-slate-800 px-1.5 py-0.5 font-mono text-xs text-slate-400">
                    {axis.id}
                  </span>
                </div>
                <span className="text-xs text-slate-400">
                  타 축 비교 시 고정 전략:{' '}
                  <span className="font-mono text-slate-200">{axis.fixedStrategyId}</span>
                </span>
              </div>

              <div className="overflow-x-auto">
                <table className="w-full min-w-[680px] border-collapse text-left text-sm">
                  <thead>
                    <tr className="border-b border-slate-800/80 text-xs font-medium text-slate-400">
                      <th className="px-4 py-3">전략</th>
                      <th className="px-4 py-3">설명</th>
                      <th className="px-4 py-3">특성</th>
                      <th className="px-4 py-3 text-right">우선순위</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-slate-800/70">
                    {axis.strategies.map((strategy) => (
                      <tr key={strategy.id} className="transition hover:bg-slate-800/30">
                        <td className="px-4 py-3.5 align-top">
                          <div className="font-medium text-slate-100">{strategy.name}</div>
                          <div className="mt-0.5 font-mono text-xs text-slate-500">
                            {strategy.id}
                          </div>
                        </td>
                        <td className="px-4 py-3.5 align-top text-slate-300">
                          {strategy.description}
                        </td>
                        <td className="px-4 py-3.5 align-top">
                          <div className="flex flex-wrap gap-1.5">
                            {strategy.baseline && (
                              <span className="inline-flex items-center rounded-full border border-sky-500/30 bg-sky-500/15 px-2 py-0.5 text-xs font-medium text-sky-300">
                                기준선
                              </span>
                            )}
                            {strategy.verificationExpectedToFail && (
                              <span className="inline-flex items-center gap-1 rounded-full border border-rose-500/30 bg-rose-500/15 px-2 py-0.5 text-xs font-medium text-rose-300">
                                <AlertTriangle className="h-3 w-3" />
                                실패 예상
                              </span>
                            )}
                            {!strategy.baseline && !strategy.verificationExpectedToFail && (
                              <span className="text-xs text-slate-500">비교 전략</span>
                            )}
                          </div>
                        </td>
                        <td className="px-4 py-3.5 text-right align-top">
                          <span className="rounded bg-slate-800 px-2 py-0.5 font-mono text-xs text-slate-300">
                            {strategy.priority}
                          </span>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </div>
          ))}
        </div>
      </section>

      {/* Response Class Descriptions */}
      <section className="space-y-4">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div>
            <h2 className="text-lg font-semibold text-white">응답 분류 기준</h2>
            <p className="text-xs text-slate-400">
              부하 생성기가 요청 결과를 네 가지 응답 분류로 집계하는 기준입니다.
            </p>
          </div>
          {manifest.responseClasses.primaryRequest && (
            <span className="rounded-lg border border-slate-800 bg-slate-900/80 px-3 py-1.5 text-xs text-slate-300">
              주 측정 요청:{' '}
              <span className="font-mono text-indigo-300">
                {manifest.responseClasses.primaryRequest}
              </span>
            </span>
          )}
        </div>

        <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
          {responseClassCards.map((card) => (
            <div key={card.key} className="rounded-xl border border-slate-800 bg-slate-900/60 p-4">
              <div className="flex items-center gap-2">
                <span className={`h-2 w-2 rounded-full ${card.dot}`} />
                <span
                  className={`rounded-md border px-2 py-0.5 text-xs font-medium ${card.accent}`}
                >
                  {card.title}
                </span>
              </div>
              <p className="mt-3 text-sm leading-relaxed text-slate-300">{card.description}</p>
            </div>
          ))}
        </div>
      </section>

      {/* Scenario Metrics Table */}
      <section className="space-y-4">
        <div className="flex items-center gap-2">
          <BarChart3 className="h-5 w-5 text-sky-400" />
          <div>
            <h2 className="text-lg font-semibold text-white">시나리오 전용 지표</h2>
            <p className="text-xs text-slate-400">
              공통 지표(TPS, 지연, 에러율) 외에 이 시나리오에서 추가 수집하는 지표입니다.
            </p>
          </div>
        </div>

        <div className="overflow-x-auto rounded-xl border border-slate-800 bg-slate-900/60">
          <table className="w-full min-w-[600px] border-collapse text-left text-sm">
            <thead>
              <tr className="border-b border-slate-800 text-xs font-medium text-slate-400">
                <th className="px-4 py-3">지표명</th>
                <th className="px-4 py-3">ID</th>
                <th className="px-4 py-3">단위</th>
                <th className="px-4 py-3">수집 출처</th>
                <th className="px-4 py-3">비고</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-800/70">
              {manifest.metrics.map((metric) => (
                <tr key={metric.id} className="transition hover:bg-slate-800/30">
                  <td className="px-4 py-3 font-medium text-slate-100">{metric.name}</td>
                  <td className="px-4 py-3 font-mono text-xs text-slate-400">{metric.id}</td>
                  <td className="px-4 py-3 text-slate-300">{metric.unit}</td>
                  <td className="px-4 py-3">
                    <span
                      className={`rounded-md border px-2 py-0.5 font-mono text-xs ${
                        metric.source === 'SERVER'
                          ? 'border-indigo-500/30 bg-indigo-500/10 text-indigo-300'
                          : 'border-emerald-500/30 bg-emerald-500/10 text-emerald-300'
                      }`}
                    >
                      {metric.source}
                    </span>
                  </td>
                  <td className="px-4 py-3 text-xs text-slate-400">
                    {metric.postprocessProgress && (
                      <span className="mr-2 rounded bg-violet-500/15 px-2 py-0.5 text-violet-300">
                        후처리 진행률
                      </span>
                    )}
                    {metric.appliesTo && metric.appliesTo.length > 0
                      ? `적용 전략: ${metric.appliesTo.join(', ')}`
                      : '모든 전략'}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </section>

      {/* Verification Checks */}
      <section className="space-y-4">
        <div className="flex items-center gap-2">
          <ShieldCheck className="h-5 w-5 text-emerald-400" />
          <div>
            <h2 className="text-lg font-semibold text-white">정합성 검증 항목</h2>
            <p className="text-xs text-slate-400">
              실험 종료 후 VERIFYING 단계에서 자동으로 검사하는 불변 조건입니다.
            </p>
          </div>
        </div>

        <div className="grid gap-3 md:grid-cols-2">
          {manifest.verificationChecks.map((check) => (
            <div
              key={check.id}
              className="flex items-start gap-3 rounded-xl border border-slate-800 bg-slate-900/60 p-4"
            >
              <CheckCircle2 className="mt-0.5 h-4 w-4 shrink-0 text-emerald-400" />
              <div className="min-w-0">
                <div className="font-mono text-xs font-medium text-indigo-300">{check.id}</div>
                <p className="mt-1 text-sm text-slate-200">{check.description}</p>
                {check.appliesTo && check.appliesTo.length > 0 && (
                  <p className="mt-1 text-xs text-slate-500">
                    적용 전략: {check.appliesTo.join(', ')}
                  </p>
                )}
              </div>
            </div>
          ))}
        </div>
      </section>

      {manifest.scenarioId === 'subscription' && <SubscriptionTestPanel />}
    </div>
  );
}
