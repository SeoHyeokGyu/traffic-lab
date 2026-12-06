import {
  Activity,
  AlertTriangle,
  ArrowLeft,
  CheckCircle2,
  Clock,
  ExternalLink,
  Gauge,
  Radio,
  ShieldAlert,
  Square,
  Users,
  Zap,
} from 'lucide-react';
import { useEffect, useMemo, useState } from 'react';
import { Link, useParams } from 'react-router';
import { apiClient } from '../api/client';
import type { RunSummary } from '../api/contract';
import { MetricsChart } from '../components/MetricsChart';
import { RunStateBadge } from '../components/RunStateBadge';
import { isCancellableState, useRunStream } from '../hooks/useRunStream';

interface FeedItem {
  id: string;
  at: string;
  kind: 'state' | 'alert' | 'scenario';
  title: string;
  detail: string;
  severity: 'info' | 'warning' | 'danger' | 'accent';
}

function formatTime(iso: string): string {
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return iso;
  return date.toLocaleTimeString('ko-KR', {
    hour12: false,
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
  });
}

function formatPercent(ratio: number | undefined): string {
  if (ratio === undefined) return '-';
  return `${(ratio * 100).toFixed(2)}%`;
}

interface RunMonitorViewProps {
  runId: string;
  run: RunSummary | null;
}

function RunMonitorView({ runId, run }: RunMonitorViewProps) {
  const stream = useRunStream(runId, {
    initialState: run?.state ?? 'QUEUED',
  });

  const canCancel = isCancellableState(stream.state);
  const effectiveQueuePosition =
    stream.state === 'QUEUED' ? (stream.queuePosition ?? run?.queuePosition) : undefined;
  const latest = stream.latestSample;

  const feedItems = useMemo<FeedItem[]>(() => {
    const items: FeedItem[] = [];

    stream.stateHistory.forEach((ev, idx) => {
      items.push({
        id: `state-${idx}-${ev.at}`,
        at: ev.at,
        kind: 'state',
        title: `상태 전환 · ${ev.state}`,
        detail:
          ev.endReason?.message ??
          (ev.queuePosition !== undefined
            ? `대기열 순서 #${ev.queuePosition}`
            : `실험 상태가 ${ev.state}(으)로 변경되었습니다.`),
        severity:
          ev.state === 'FAILED' || ev.state === 'ABORTED'
            ? 'danger'
            : ev.state === 'CANCELLED'
              ? 'warning'
              : 'info',
      });
    });

    stream.alerts.forEach((alert, idx) => {
      items.push({
        id: `alert-${idx}-${alert.at}`,
        at: alert.at,
        kind: 'alert',
        title: `안전 경고 · ${alert.kind}`,
        detail: alert.message,
        severity: alert.kind === 'MEMORY_WARNING' ? 'warning' : 'danger',
      });
    });

    stream.scenarioEvents.forEach((ev, idx) => {
      const attrs = ev.attributes
        ? Object.entries(ev.attributes)
            .map(([k, v]) => `${k}=${v}`)
            .join(', ')
        : '';
      items.push({
        id: `scenario-${idx}-${ev.at}`,
        at: ev.at,
        kind: 'scenario',
        title: `시나리오 이벤트 · ${ev.eventId} (${ev.second}s)`,
        detail: attrs || '시나리오에서 발생한 이벤트입니다.',
        severity: 'accent',
      });
    });

    return items.sort((a, b) => new Date(b.at).getTime() - new Date(a.at).getTime());
  }, [stream.stateHistory, stream.alerts, stream.scenarioEvents]);

  return (
    <div className="mx-auto max-w-6xl space-y-6">
      {/* Header */}
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div>
          <div className="flex flex-wrap items-center gap-2">
            <span className="inline-flex items-center rounded-md border border-indigo-500/30 bg-indigo-500/10 px-2 py-0.5 font-mono text-xs text-indigo-300">
              S-04 · RUN MONITOR
            </span>
            <span
              className={`inline-flex items-center gap-1.5 rounded-full border px-2 py-0.5 text-[11px] font-medium ${
                stream.connected
                  ? 'border-emerald-500/30 bg-emerald-500/10 text-emerald-300'
                  : 'border-slate-700 bg-slate-800/80 text-slate-400'
              }`}
            >
              <Radio className={`h-3 w-3 ${stream.connected ? 'animate-pulse' : ''}`} />
              {stream.connected ? 'SSE 연결됨' : '스트림 종료'}
            </span>
            {stream.lastEventId !== null && (
              <span className="font-mono text-[11px] text-slate-500">
                Last-Event-ID: {stream.lastEventId}
              </span>
            )}
          </div>
          <h1 className="mt-2 text-2xl font-semibold tracking-tight text-white">실행 모니터</h1>
          <p className="mt-1 font-mono text-xs text-slate-400">runId: {runId}</p>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <button
            type="button"
            disabled={!canCancel || stream.isCancelling}
            onClick={() => void stream.cancel()}
            className={`inline-flex items-center gap-1.5 rounded-lg border px-3.5 py-2 text-sm font-medium transition ${
              canCancel && !stream.isCancelling
                ? 'border-rose-500/40 bg-rose-500/15 text-rose-200 hover:border-rose-400/60 hover:bg-rose-500/25'
                : 'cursor-not-allowed border-slate-800 bg-slate-900/60 text-slate-500'
            }`}
          >
            <Square className="h-3.5 w-3.5 fill-current" />
            {stream.isCancelling ? '취소 요청 중...' : '실험 취소'}
          </button>

          {stream.state === 'COMPLETED' && (
            <Link
              to={`/runs/${encodeURIComponent(runId)}`}
              className="inline-flex items-center gap-1.5 rounded-lg border border-indigo-500/40 bg-indigo-500/15 px-3.5 py-2 text-sm font-medium text-indigo-200 transition hover:bg-indigo-500/25"
            >
              결과 상세
              <ExternalLink className="h-3.5 w-3.5" />
            </Link>
          )}

          <Link
            to="/"
            className="inline-flex items-center gap-1.5 rounded-lg border border-slate-800 bg-slate-900 px-3 py-2 text-sm text-slate-300 transition hover:border-slate-700 hover:text-white"
          >
            <ArrowLeft className="h-4 w-4" />
            대시보드로
          </Link>
        </div>
      </div>

      {/* Run metadata & state bar */}
      <div className="rounded-xl border border-slate-800 bg-slate-900/60 p-5">
        <div className="flex flex-wrap items-center justify-between gap-4">
          <div className="flex flex-wrap items-center gap-3">
            <RunStateBadge state={stream.state} />
            {effectiveQueuePosition !== undefined && (
              <span className="rounded-md border border-slate-700 bg-slate-800/70 px-2.5 py-1 text-xs font-medium text-slate-200">
                대기열 순서 #{effectiveQueuePosition}
              </span>
            )}
            {latest && (
              <span className="font-mono text-xs text-slate-400">
                경과 {latest.second}s · 구간 {latest.phase}
                {latest.faultActive ? ' · 장애 활성' : ''}
              </span>
            )}
          </div>
          {run && <span className="text-xs text-slate-400">요청자: {run.requestedBy}</span>}
        </div>

        {stream.endReason && (
          <div
            className={`mt-4 flex items-center gap-2 rounded-lg border px-3.5 py-2.5 text-xs ${
              stream.state === 'COMPLETED'
                ? 'border-emerald-500/30 bg-emerald-500/10 text-emerald-200'
                : stream.state === 'CANCELLED'
                  ? 'border-amber-500/30 bg-amber-500/10 text-amber-200'
                  : 'border-rose-500/30 bg-rose-500/10 text-rose-200'
            }`}
          >
            {stream.state === 'COMPLETED' ? (
              <CheckCircle2 className="h-4 w-4 shrink-0" />
            ) : (
              <AlertTriangle className="h-4 w-4 shrink-0" />
            )}
            <span>
              <strong className="font-mono">{stream.endReason.code}</strong>
              {stream.endReason.message ? ` — ${stream.endReason.message}` : ''}
            </span>
          </div>
        )}

        {stream.error && (
          <div className="mt-4 flex items-center gap-2 rounded-lg border border-rose-500/30 bg-rose-500/10 px-3.5 py-2.5 text-xs text-rose-200">
            <ShieldAlert className="h-4 w-4 shrink-0" />
            <span>{stream.error}</span>
          </div>
        )}

        {run && (
          <dl className="mt-4 grid gap-4 border-t border-slate-800 pt-4 sm:grid-cols-3">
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
        )}
      </div>

      {/* Live KPI cards */}
      <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-5">
        <div className="rounded-xl border border-slate-800 bg-slate-900/60 p-4">
          <div className="flex items-center justify-between text-xs text-slate-400">
            <span>현재 TPS</span>
            <Activity className="h-3.5 w-3.5 text-indigo-400" />
          </div>
          <p className="mt-2 font-mono text-2xl font-semibold tabular-nums text-white">
            {latest ? latest.tps.toLocaleString('ko-KR') : '-'}
          </p>
          <p className="mt-1 text-[11px] text-slate-500">req/s (전체 응답)</p>
        </div>

        <div className="rounded-xl border border-slate-800 bg-slate-900/60 p-4">
          <div className="flex items-center justify-between text-xs text-slate-400">
            <span>성공 TPS</span>
            <Zap className="h-3.5 w-3.5 text-emerald-400" />
          </div>
          <p className="mt-2 font-mono text-2xl font-semibold tabular-nums text-emerald-300">
            {latest ? latest.successTps.toLocaleString('ko-KR') : '-'}
          </p>
          <p className="mt-1 text-[11px] text-slate-500">req/s (success)</p>
        </div>

        <div className="rounded-xl border border-slate-800 bg-slate-900/60 p-4">
          <div className="flex items-center justify-between text-xs text-slate-400">
            <span>지연 p99</span>
            <Clock className="h-3.5 w-3.5 text-rose-400" />
          </div>
          <p className="mt-2 font-mono text-2xl font-semibold tabular-nums text-white">
            {latest?.latencyMillis.p99 !== undefined ? `${latest.latencyMillis.p99}ms` : '-'}
          </p>
          <p className="mt-1 text-[11px] text-slate-500">
            p50 {latest?.latencyMillis.p50 ?? '-'}ms · p95 {latest?.latencyMillis.p95 ?? '-'}ms
          </p>
        </div>

        <div className="rounded-xl border border-slate-800 bg-slate-900/60 p-4">
          <div className="flex items-center justify-between text-xs text-slate-400">
            <span>에러율</span>
            <Gauge className="h-3.5 w-3.5 text-amber-400" />
          </div>
          <p
            className={`mt-2 font-mono text-2xl font-semibold tabular-nums ${
              latest && latest.errorRate >= 0.05 ? 'text-rose-300' : 'text-white'
            }`}
          >
            {formatPercent(latest?.errorRate)}
          </p>
          <p className="mt-1 text-[11px] text-slate-500">
            경합 {formatPercent(latest?.contentionRate)} · 거절{' '}
            {formatPercent(latest?.rejectionRate)}
          </p>
        </div>

        <div className="rounded-xl border border-slate-800 bg-slate-900/60 p-4">
          <div className="flex items-center justify-between text-xs text-slate-400">
            <span>활성 VU</span>
            <Users className="h-3.5 w-3.5 text-sky-400" />
          </div>
          <p className="mt-2 font-mono text-2xl font-semibold tabular-nums text-sky-300">
            {latest ? latest.activeVirtualUsers.toLocaleString('ko-KR') : '-'}
          </p>
          <p className="mt-1 text-[11px] text-slate-500">
            DB 커넥션 {latest?.dbActiveConnections ?? '-'}
          </p>
        </div>
      </div>

      {/* Time-series chart */}
      <MetricsChart samples={stream.samples} height={270} title="실시간 1초 지표 스트림" />

      {/* Event & Alert log feed */}
      <section className="rounded-xl border border-slate-800 bg-slate-900/60 p-5">
        <div className="flex items-center justify-between">
          <h2 className="text-sm font-semibold text-white">이벤트 · 안전 경고 로그</h2>
          <span className="font-mono text-xs text-slate-500">{feedItems.length}건</span>
        </div>

        {feedItems.length === 0 ? (
          <p className="mt-4 text-xs text-slate-500">
            수신된 상태 변경 또는 경고 이벤트가 없습니다.
          </p>
        ) : (
          <ul className="mt-4 max-h-64 space-y-2 overflow-y-auto pr-1">
            {feedItems.map((item) => {
              const badgeStyle =
                item.severity === 'danger'
                  ? 'border-rose-500/30 bg-rose-500/10 text-rose-300'
                  : item.severity === 'warning'
                    ? 'border-amber-500/30 bg-amber-500/10 text-amber-300'
                    : item.severity === 'accent'
                      ? 'border-indigo-500/30 bg-indigo-500/10 text-indigo-300'
                      : 'border-slate-700 bg-slate-800/80 text-slate-300';

              return (
                <li
                  key={item.id}
                  className="flex flex-wrap items-start justify-between gap-2 rounded-lg border border-slate-800/80 bg-slate-950/50 px-3.5 py-2.5 text-xs"
                >
                  <div className="space-y-1">
                    <span
                      className={`inline-flex items-center rounded border px-1.5 py-0.5 font-mono text-[10px] font-medium ${badgeStyle}`}
                    >
                      {item.title}
                    </span>
                    <p className="text-slate-300">{item.detail}</p>
                  </div>
                  <time className="font-mono text-[11px] tabular-nums text-slate-500">
                    {formatTime(item.at)}
                  </time>
                </li>
              );
            })}
          </ul>
        )}
      </section>
    </div>
  );
}

export function RunMonitorPage() {
  const { runId = '' } = useParams();
  const [run, setRun] = useState<RunSummary | null>(null);
  const [loading, setLoading] = useState(true);

  useEffect(() => {
    let cancelled = false;
    setLoading(true);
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
    return <div className="mx-auto max-w-6xl h-56 animate-pulse rounded-xl bg-slate-900" />;
  }

  return <RunMonitorView key={runId} runId={runId} run={run} />;
}
