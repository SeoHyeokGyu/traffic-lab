import {
  Activity,
  ArrowLeft,
  CalendarClock,
  Clock,
  Film,
  Gauge,
  Pause,
  Play,
  RotateCcw,
  Users,
  Zap,
} from 'lucide-react';
import { useEffect, useMemo, useState } from 'react';
import { Link, useParams } from 'react-router';
import { apiClient } from '../api/client';
import type { MetricSample, Phase, RunSummary } from '../api/contract';
import { MetricsChart } from '../components/MetricsChart';
import { RunStateBadge } from '../components/RunStateBadge';

type PlaybackSpeed = 1 | 2 | 4;

const SPEEDS: PlaybackSpeed[] = [1, 2, 4];

function generateRecordedSeries(runId: string, durationSeconds = 60): MetricSample[] {
  const series: MetricSample[] = [];

  for (let second = 0; second < durationSeconds; second += 1) {
    let phase: Phase = 'HOLD';
    if (second < 10) {
      phase = 'RAMP';
    } else if (second < 36) {
      phase = 'HOLD';
    } else if (second < 50) {
      phase = 'SURGE';
    } else {
      phase = 'POSTPROCESS';
    }

    const faultActive = second >= 22 && second <= 30;
    const wave = Math.sin(second * 0.55) * 22 + Math.cos(second * 1.1) * 12;

    let activeVirtualUsers = 250;
    let totalTps = 720;
    let p50 = 20;
    let p95 = 52;
    let p99 = 84;
    let rejectionRatio = 0.04;
    let contentionRatio = 0.03;
    let failureRatio = 0.005;

    if (phase === 'RAMP') {
      const ratio = (second + 1) / 10;
      activeVirtualUsers = Math.round(30 + ratio * 220);
      totalTps = Math.round(110 + ratio * 610 + wave * 0.5);
      p50 = Math.round(12 + ratio * 8);
      p95 = Math.round(28 + ratio * 24);
      p99 = Math.round(44 + ratio * 38);
      rejectionRatio = 0.02;
      contentionRatio = 0.015;
      failureRatio = 0.002;
    } else if (phase === 'HOLD') {
      activeVirtualUsers = 250;
      if (faultActive) {
        const depth = Math.sin(((second - 22) / 8) * Math.PI);
        totalTps = Math.round(440 - depth * 110 + wave);
        p50 = Math.round(72 + depth * 55);
        p95 = Math.round(210 + depth * 120);
        p99 = Math.round(340 + depth * 150);
        rejectionRatio = 0.08;
        contentionRatio = 0.14 + depth * 0.06;
        failureRatio = 0.1 + depth * 0.07;
      } else {
        totalTps = Math.round(725 + wave);
        p50 = Math.round(21 + Math.abs(wave) * 0.18);
        p95 = Math.round(52 + Math.abs(wave) * 0.45);
        p99 = Math.round(84 + Math.abs(wave) * 0.75);
      }
    } else if (phase === 'SURGE') {
      const surgePos = (second - 36) / 13;
      const bell = Math.sin(surgePos * Math.PI);
      activeVirtualUsers = Math.round(250 + bell * 180);
      totalTps = Math.round(760 + bell * 340 + wave);
      p50 = Math.round(28 + bell * 26);
      p95 = Math.round(78 + bell * 72);
      p99 = Math.round(135 + bell * 115);
      rejectionRatio = 0.08 + bell * 0.06;
      contentionRatio = 0.06 + bell * 0.05;
      failureRatio = 0.015 + bell * 0.02;
    } else {
      const drainStep = second - 50;
      const drainRatio = Math.max(0.08, 1 - drainStep * 0.1);
      activeVirtualUsers = Math.round(220 * drainRatio);
      totalTps = Math.max(35, Math.round(580 * drainRatio + wave * 0.3));
      p50 = Math.round(16 + drainRatio * 7);
      p95 = Math.round(36 + drainRatio * 18);
      p99 = Math.round(58 + drainRatio * 28);
      rejectionRatio = 0.02;
      contentionRatio = 0.01;
      failureRatio = 0.002;
    }

    const clampedTps = Math.max(10, totalTps);
    const failure = Math.round(clampedTps * failureRatio);
    const contention = Math.round(clampedTps * contentionRatio);
    const rejected = Math.round(clampedTps * rejectionRatio);
    const success = Math.max(0, clampedTps - failure - contention - rejected);

    series.push({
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
      tps: clampedTps,
      successTps: success,
      latencyMillis: {
        p50,
        p95,
        p99,
      },
      errorRate: Number((failure / clampedTps).toFixed(4)),
      rejectionRate: Number((rejected / clampedTps).toFixed(4)),
      contentionRate: Number((contention / clampedTps).toFixed(4)),
      activeVirtualUsers,
      dbActiveConnections: faultActive ? 48 : Math.min(42, Math.round(activeVirtualUsers * 0.15)),
      targetCpu: Number(
        Math.min(0.96, faultActive ? 0.86 : 0.22 + (clampedTps / 1200) * 0.56).toFixed(2),
      ),
      scenario: {
        remainingSeats: Math.max(0, 10000 - second * 165),
      },
    });
  }

  return series;
}

function formatClock(seconds: number): string {
  const m = Math.floor(seconds / 60);
  const s = seconds % 60;
  return `${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`;
}

function formatPercent(ratio: number | undefined): string {
  if (ratio === undefined) return '-';
  return `${(ratio * 100).toFixed(2)}%`;
}

export function ReplayPage() {
  const { runId = 'recorded-demo' } = useParams();
  const [run, setRun] = useState<RunSummary | null>(null);
  const [allSamples, setAllSamples] = useState<MetricSample[]>([]);
  const [loading, setLoading] = useState(true);
  const [currentIndex, setCurrentIndex] = useState(0);
  const [playing, setPlaying] = useState(false);
  const [speed, setSpeed] = useState<PlaybackSpeed>(1);

  useEffect(() => {
    let cancelled = false;
    setLoading(true);
    setPlaying(false);
    setCurrentIndex(0);

    async function load() {
      const found = await apiClient.getRun(runId);
      let loadedSamples: MetricSample[] | null = null;

      if (!apiClient.isMockMode) {
        try {
          const response = await fetch(`/api/runs/${encodeURIComponent(runId)}/metrics`);
          if (response.ok) {
            const data = (await response.json()) as MetricSample[];
            if (Array.isArray(data) && data.length > 0) {
              loadedSamples = data;
            }
          }
        } catch {
          // Fall back to deterministic 60-second recording sample
        }
      }

      if (cancelled) return;
      setRun(found);
      const series = loadedSamples ?? generateRecordedSeries(runId, 60);
      setAllSamples(series);
      setCurrentIndex(Math.min(10, Math.max(0, series.length - 1)));
      setLoading(false);
    }

    void load();
    return () => {
      cancelled = true;
    };
  }, [runId]);

  const maxIndex = Math.max(0, allSamples.length - 1);

  useEffect(() => {
    if (!playing || allSamples.length === 0) return;

    const intervalMs = Math.round(1000 / speed);
    const id = window.setInterval(() => {
      setCurrentIndex((prev) => {
        if (prev >= maxIndex) {
          setPlaying(false);
          return maxIndex;
        }
        return prev + 1;
      });
    }, intervalMs);

    return () => {
      window.clearInterval(id);
    };
  }, [playing, speed, allSamples.length, maxIndex]);

  const visibleSamples = useMemo(
    () => allSamples.slice(0, currentIndex + 1),
    [allSamples, currentIndex],
  );

  const currentSample = visibleSamples.length > 0 ? visibleSamples[visibleSamples.length - 1] : null;
  const recordedTimestamp = run?.finishedAt ?? run?.createdAt ?? '2026-12-05T14:30:00Z';

  const handleTogglePlay = () => {
    if (allSamples.length === 0) return;
    if (!playing && currentIndex >= maxIndex) {
      setCurrentIndex(0);
    }
    setPlaying((prev) => !prev);
  };

  const handleReset = () => {
    setPlaying(false);
    setCurrentIndex(0);
  };

  if (loading) {
    return <div className="mx-auto max-w-6xl h-56 animate-pulse rounded-xl bg-slate-900" />;
  }

  return (
    <div className="mx-auto max-w-6xl space-y-6">
      {/* Header with prominent "녹화된 결과" badge */}
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div>
          <div className="flex flex-wrap items-center gap-2">
            <span className="inline-flex items-center rounded-md border border-indigo-500/30 bg-indigo-500/10 px-2 py-0.5 font-mono text-xs text-indigo-300">
              S-08 · RECORDING REPLAY
            </span>
            <span className="inline-flex items-center gap-1.5 rounded-full border border-amber-400/40 bg-amber-500/15 px-3 py-0.5 text-xs font-semibold text-amber-200 shadow-sm">
              <Film className="h-3.5 w-3.5" />
              녹화된 결과
            </span>
            <span className="inline-flex items-center gap-1 text-xs tabular-nums text-slate-400">
              <CalendarClock className="h-3.5 w-3.5 text-slate-500" />
              녹화 일시: {new Date(recordedTimestamp).toLocaleString('ko-KR')}
            </span>
          </div>
          <h1 className="mt-2 text-2xl font-semibold tracking-tight text-white">녹화 재생</h1>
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

      {/* Metadata strip */}
      <div className="flex flex-wrap items-center justify-between gap-4 rounded-xl border border-slate-800 bg-slate-900/60 px-5 py-4">
        <div className="flex flex-wrap items-center gap-3">
          <RunStateBadge state={run?.state ?? 'COMPLETED'} />
          <span className="text-sm font-medium text-white">
            {run?.scenarioId ?? 'ticketing'}
          </span>
          <span className="font-mono text-xs text-indigo-300">
            {run ? `${run.strategy.axisId} / ${run.strategy.strategyId}` : 'seat-hold / optimistic-lock'}
          </span>
        </div>
        <div className="font-mono text-xs text-slate-400">
          전체 길이 {formatClock(allSamples.length)} · 현재 구간{' '}
          <span className="text-slate-200">{currentSample?.phase ?? '-'}</span>
          {currentSample?.faultActive ? (
            <span className="ml-1.5 text-rose-300">· 장애 주입 중</span>
          ) : null}
        </div>
      </div>

      {/* Playback controls & timeline scrubber */}
      <section className="rounded-xl border border-slate-800 bg-slate-900/60 p-5">
        <div className="flex flex-wrap items-center justify-between gap-4">
          <div className="flex items-center gap-2">
            <button
              type="button"
              onClick={handleTogglePlay}
              className="inline-flex items-center gap-1.5 rounded-lg border border-indigo-500/40 bg-indigo-500/20 px-4 py-2 text-sm font-medium text-indigo-100 transition hover:bg-indigo-500/30"
            >
              {playing ? <Pause className="h-4 w-4" /> : <Play className="h-4 w-4" />}
              {playing ? '일시 정지' : currentIndex >= maxIndex ? '다시 재생' : '재생'}
            </button>

            <button
              type="button"
              onClick={handleReset}
              className="inline-flex items-center gap-1.5 rounded-lg border border-slate-800 bg-slate-950/70 px-3 py-2 text-xs font-medium text-slate-300 transition hover:border-slate-700 hover:text-white"
            >
              <RotateCcw className="h-3.5 w-3.5" />
              처음으로
            </button>
          </div>

          <div className="flex items-center gap-2">
            <span className="text-xs text-slate-400">재생 속도</span>
            <div
              role="group"
              aria-label="재생 속도 선택"
              className="inline-flex rounded-lg border border-slate-800 bg-slate-950/80 p-0.5"
            >
              {SPEEDS.map((option) => (
                <button
                  key={option}
                  type="button"
                  onClick={() => setSpeed(option)}
                  className={`rounded-md px-2.5 py-1 font-mono text-xs font-medium transition ${
                    speed === option
                      ? 'bg-indigo-500/25 text-indigo-200'
                      : 'text-slate-400 hover:text-slate-200'
                  }`}
                >
                  {option}x
                </button>
              ))}
            </div>
          </div>
        </div>

        <div className="mt-4 space-y-2">
          <div className="flex items-center justify-between font-mono text-xs tabular-nums text-slate-400">
            <span>{formatClock(currentSample?.second ?? 0)}</span>
            <span>
              {currentIndex + 1} / {allSamples.length}s
            </span>
            <span>{formatClock(allSamples.length > 0 ? allSamples[maxIndex].second : 0)}</span>
          </div>
          <input
            type="range"
            aria-label="재생 타임라인 위치"
            min={0}
            max={maxIndex}
            step={1}
            value={currentIndex}
            onChange={(event) => {
              setPlaying(false);
              setCurrentIndex(Number(event.target.value));
            }}
            className="h-2 w-full cursor-pointer appearance-none rounded-lg bg-slate-800 accent-indigo-400"
          />
        </div>
      </section>

      {/* Current frame KPI cards */}
      <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-5">
        <div className="rounded-xl border border-slate-800 bg-slate-900/60 p-4">
          <div className="flex items-center justify-between text-xs text-slate-400">
            <span>현재 TPS</span>
            <Activity className="h-3.5 w-3.5 text-indigo-400" />
          </div>
          <p className="mt-2 font-mono text-2xl font-semibold tabular-nums text-white">
            {currentSample ? currentSample.tps.toLocaleString('ko-KR') : '-'}
          </p>
          <p className="mt-1 text-[11px] text-slate-500">req/s (전체 응답)</p>
        </div>

        <div className="rounded-xl border border-slate-800 bg-slate-900/60 p-4">
          <div className="flex items-center justify-between text-xs text-slate-400">
            <span>성공 TPS</span>
            <Zap className="h-3.5 w-3.5 text-emerald-400" />
          </div>
          <p className="mt-2 font-mono text-2xl font-semibold tabular-nums text-emerald-300">
            {currentSample ? currentSample.successTps.toLocaleString('ko-KR') : '-'}
          </p>
          <p className="mt-1 text-[11px] text-slate-500">req/s (success)</p>
        </div>

        <div className="rounded-xl border border-slate-800 bg-slate-900/60 p-4">
          <div className="flex items-center justify-between text-xs text-slate-400">
            <span>지연 p99</span>
            <Clock className="h-3.5 w-3.5 text-rose-400" />
          </div>
          <p className="mt-2 font-mono text-2xl font-semibold tabular-nums text-white">
            {currentSample?.latencyMillis.p99 !== undefined
              ? `${currentSample.latencyMillis.p99}ms`
              : '-'}
          </p>
          <p className="mt-1 text-[11px] text-slate-500">
            p50 {currentSample?.latencyMillis.p50 ?? '-'}ms · p95{' '}
            {currentSample?.latencyMillis.p95 ?? '-'}ms
          </p>
        </div>

        <div className="rounded-xl border border-slate-800 bg-slate-900/60 p-4">
          <div className="flex items-center justify-between text-xs text-slate-400">
            <span>에러율</span>
            <Gauge className="h-3.5 w-3.5 text-amber-400" />
          </div>
          <p
            className={`mt-2 font-mono text-2xl font-semibold tabular-nums ${
              currentSample && currentSample.errorRate >= 0.05 ? 'text-rose-300' : 'text-white'
            }`}
          >
            {formatPercent(currentSample?.errorRate)}
          </p>
          <p className="mt-1 text-[11px] text-slate-500">
            경합 {formatPercent(currentSample?.contentionRate)} · 거절{' '}
            {formatPercent(currentSample?.rejectionRate)}
          </p>
        </div>

        <div className="rounded-xl border border-slate-800 bg-slate-900/60 p-4">
          <div className="flex items-center justify-between text-xs text-slate-400">
            <span>활성 VU</span>
            <Users className="h-3.5 w-3.5 text-sky-400" />
          </div>
          <p className="mt-2 font-mono text-2xl font-semibold tabular-nums text-sky-300">
            {currentSample ? currentSample.activeVirtualUsers.toLocaleString('ko-KR') : '-'}
          </p>
          <p className="mt-1 text-[11px] text-slate-500">
            DB 커넥션 {currentSample?.dbActiveConnections ?? '-'}
          </p>
        </div>
      </div>

      {/* MetricsChart driven by scrubbed replay slice */}
      <MetricsChart samples={visibleSamples} height={270} title="녹화 시계열 재생 차트" />
    </div>
  );
}
