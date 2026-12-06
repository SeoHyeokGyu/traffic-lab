import { ArrowLeft, Radio } from 'lucide-react';
import { useEffect, useState } from 'react';
import { Link, useParams } from 'react-router';
import { apiClient } from '../api/client';
import type { RunSummary } from '../api/contract';
import { RunStateBadge } from '../components/RunStateBadge';

export function RunMonitorPage() {
  const { runId = '' } = useParams();
  const [run, setRun] = useState<RunSummary | null>(null);
  const [loading, setLoading] = useState(true);

  useEffect(() => {
    let cancelled = false;
    async function load() {
      const found = await apiClient.getRun(runId);
      if (cancelled) return;
      setRun(found);
      setLoading(false);
    }
    void load();
    return () => {
      cancelled = true;
    };
  }, [runId]);

  if (loading) {
    return <div className="mx-auto max-w-4xl h-48 animate-pulse rounded-xl bg-slate-900" />;
  }

  return (
    <div className="mx-auto max-w-4xl space-y-6">
      <div className="flex items-center justify-between">
        <div>
          <span className="inline-flex items-center rounded-md border border-indigo-500/30 bg-indigo-500/10 px-2 py-0.5 font-mono text-xs text-indigo-300">
            S-04 · RUN MONITOR
          </span>
          <h1 className="mt-2 text-2xl font-semibold tracking-tight text-white">실행 모니터</h1>
          <p className="mt-1 font-mono text-xs text-slate-400">runId: {runId}</p>
        </div>
        <Link
          to="/"
          className="inline-flex items-center gap-1.5 rounded-lg border border-slate-800 bg-slate-900 px-3 py-2 text-sm text-slate-300 transition hover:border-slate-700 hover:text-white"
        >
          <ArrowLeft className="h-4 w-4" />
          대시보드로
        </Link>
      </div>

      {run ? (
        <div className="rounded-xl border border-slate-800 bg-slate-900/60 p-6">
          <div className="flex flex-wrap items-center justify-between gap-4">
            <div className="flex items-center gap-3">
              <RunStateBadge state={run.state} />
              {run.state === 'QUEUED' && run.queuePosition !== undefined && (
                <span className="text-sm text-slate-300">대기열 순서 #{run.queuePosition}</span>
              )}
            </div>
            <span className="text-xs text-slate-400">요청자: {run.requestedBy}</span>
          </div>

          <dl className="mt-5 grid gap-4 border-t border-slate-800 pt-5 sm:grid-cols-3">
            <div>
              <dt className="text-xs text-slate-500">시나리오</dt>
              <dd className="mt-1 font-medium text-white">{run.scenarioId}</dd>
            </div>
            <div>
              <dt className="text-xs text-slate-500">비교 축 / 전략</dt>
              <dd className="mt-1 font-mono text-sm text-indigo-300">
                {run.strategy.axisId} / {run.strategy.strategyId}
              </dd>
            </div>
            <div>
              <dt className="text-xs text-slate-500">요청 시각</dt>
              <dd className="mt-1 text-sm tabular-nums text-slate-300">
                {new Date(run.createdAt).toLocaleString('ko-KR')}
              </dd>
            </div>
          </dl>
        </div>
      ) : (
        <div className="rounded-xl border border-slate-800 bg-slate-900/60 p-6 text-sm text-slate-400">
          해당 실험 정보를 찾을 수 없습니다.
        </div>
      )}

      <div className="rounded-xl border border-dashed border-slate-700 bg-slate-900/40 p-6">
        <div className="flex items-center gap-2 text-sm font-medium text-slate-200">
          <Radio className="h-4 w-4 text-indigo-400" />
          실시간 SSE 지표 차트 연동 예정 (M2 ~ M3)
        </div>
        <p className="mt-2 text-xs leading-relaxed text-slate-400">
          <code>/api/runs/{'{runId}'}/stream</code> SSE 스트림을 연결해 1초 단위 TPS, 지연
          p50/p95/p99, 응답 분류, 장애 구간 배경 및 취소 버튼을 표시할 예정입니다.
        </p>
      </div>
    </div>
  );
}
