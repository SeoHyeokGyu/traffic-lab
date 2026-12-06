import type { EChartsOption, MarkAreaComponentOption } from 'echarts';
import * as echarts from 'echarts';
import { Activity, Clock, Layers } from 'lucide-react';
import { useEffect, useMemo, useRef, useState } from 'react';
import type { MetricSample, Phase } from '../api/contract';
import { type Theme, useTheme } from '../context/ThemeContext';

const CHART_PALETTE: Record<
  Theme,
  {
    tooltipBg: string;
    tooltipBorder: string;
    tooltipText: string;
    axisPointer: string;
    legendText: string;
    axisLine: string;
    axisLabel: string;
    axisName: string;
    splitLineX: string;
    splitLineY: string;
    phaseLabel: string;
    faultLabel: string;
  }
> = {
  dark: {
    tooltipBg: '#0f172a',
    tooltipBorder: '#334155',
    tooltipText: '#e2e8f0',
    axisPointer: '#64748b',
    legendText: '#cbd5e1',
    axisLine: '#334155',
    axisLabel: '#94a3b8',
    axisName: '#64748b',
    splitLineX: 'rgba(51, 65, 85, 0.35)',
    splitLineY: 'rgba(51, 65, 85, 0.45)',
    phaseLabel: '#94a3b8',
    faultLabel: '#fda4af',
  },
  light: {
    tooltipBg: '#ffffff',
    tooltipBorder: '#cbd5e1',
    tooltipText: '#0f172a',
    axisPointer: '#94a3b8',
    legendText: '#334155',
    axisLine: '#cbd5e1',
    axisLabel: '#475569',
    axisName: '#64748b',
    splitLineX: 'rgba(148, 163, 184, 0.28)',
    splitLineY: 'rgba(148, 163, 184, 0.35)',
    phaseLabel: '#475569',
    faultLabel: '#be123c',
  },
};

export interface MetricsChartProps {
  samples: MetricSample[];
  height?: number;
  title?: string;
}

type ChartTab = 'split' | 'throughput' | 'latency';

const PHASE_META: Record<Phase, { label: string; bandColor: string; pillClass: string }> = {
  WARMUP: {
    label: 'WARMUP',
    bandColor: 'rgba(148, 163, 184, 0.07)',
    pillClass: 'border-slate-700 bg-slate-800/70 text-slate-300',
  },
  RAMP: {
    label: 'RAMP',
    bandColor: 'rgba(56, 189, 248, 0.09)',
    pillClass: 'border-sky-500/30 bg-sky-500/10 text-sky-300',
  },
  HOLD: {
    label: 'HOLD',
    bandColor: 'rgba(99, 102, 241, 0.09)',
    pillClass: 'border-indigo-500/30 bg-indigo-500/10 text-indigo-300',
  },
  SURGE: {
    label: 'SURGE',
    bandColor: 'rgba(245, 158, 11, 0.11)',
    pillClass: 'border-amber-500/30 bg-amber-500/10 text-amber-300',
  },
  POSTPROCESS: {
    label: 'POSTPROCESS',
    bandColor: 'rgba(167, 139, 250, 0.09)',
    pillClass: 'border-violet-500/30 bg-violet-500/10 text-violet-300',
  },
};

type MarkAreaData = NonNullable<MarkAreaComponentOption['data']>;

function buildMarkAreaData(samples: MetricSample[], theme: Theme): MarkAreaData {
  if (samples.length === 0) return [];
  const palette = CHART_PALETTE[theme];

  const areas: MarkAreaData = [];

  // Contiguous phase bands
  let phaseStart = samples[0].second;
  let currentPhase = samples[0].phase;

  for (let i = 1; i < samples.length; i += 1) {
    const sample = samples[i];
    if (sample.phase !== currentPhase) {
      const prevSecond = samples[i - 1].second;
      const meta = PHASE_META[currentPhase];
      areas.push([
        {
          name: meta.label,
          xAxis: phaseStart,
          itemStyle: { color: meta.bandColor },
          label: {
            color: palette.phaseLabel,
            fontSize: 10,
            fontFamily: 'ui-monospace, SFMono-Regular, Menlo, monospace',
            position: 'insideTopLeft',
            distance: 6,
          },
        },
        { xAxis: prevSecond + 1 },
      ]);
      phaseStart = sample.second;
      currentPhase = sample.phase;
    }
  }

  const lastSample = samples[samples.length - 1];
  const lastMeta = PHASE_META[currentPhase];
  areas.push([
    {
      name: lastMeta.label,
      xAxis: phaseStart,
      itemStyle: { color: lastMeta.bandColor },
      label: {
        color: palette.phaseLabel,
        fontSize: 10,
        fontFamily: 'ui-monospace, SFMono-Regular, Menlo, monospace',
        position: 'insideTopLeft',
        distance: 6,
      },
    },
    { xAxis: lastSample.second + 1 },
  ]);

  // Contiguous faultActive intervals in subtle rose/red band
  let faultStart: number | null = null;
  for (let i = 0; i < samples.length; i += 1) {
    const sample = samples[i];
    if (sample.faultActive && faultStart === null) {
      faultStart = sample.second;
    } else if (!sample.faultActive && faultStart !== null) {
      const prevSecond = samples[i - 1].second;
      areas.push([
        {
          name: '장애 주입',
          xAxis: faultStart,
          itemStyle: {
            color: 'rgba(244, 63, 94, 0.16)',
            borderColor: 'rgba(244, 63, 94, 0.45)',
            borderWidth: 1,
            borderType: 'dashed',
          },
          label: {
            color: palette.faultLabel,
            fontSize: 10,
            fontWeight: 600,
            position: 'insideTopRight',
            distance: 6,
          },
        },
        { xAxis: prevSecond + 1 },
      ]);
      faultStart = null;
    }
  }

  if (faultStart !== null) {
    areas.push([
      {
        name: '장애 주입',
        xAxis: faultStart,
        itemStyle: {
          color: 'rgba(244, 63, 94, 0.16)',
          borderColor: 'rgba(244, 63, 94, 0.45)',
          borderWidth: 1,
          borderType: 'dashed',
        },
        label: {
          color: palette.faultLabel,
          fontSize: 10,
          fontWeight: 600,
          position: 'insideTopRight',
          distance: 6,
        },
      },
      { xAxis: lastSample.second + 1 },
    ]);
  }

  return areas;
}

function buildThroughputOption(
  samples: MetricSample[],
  markAreaData: MarkAreaData,
  theme: Theme,
): EChartsOption {
  const maxSecond = samples.length > 0 ? samples[samples.length - 1].second + 1 : 10;
  const palette = CHART_PALETTE[theme];

  return {
    backgroundColor: 'transparent',
    animation: false,
    grid: {
      top: 42,
      right: 20,
      bottom: 32,
      left: 52,
    },
    tooltip: {
      trigger: 'axis',
      backgroundColor: palette.tooltipBg,
      borderColor: palette.tooltipBorder,
      textStyle: {
        color: palette.tooltipText,
        fontSize: 12,
      },
      axisPointer: {
        type: 'line',
        lineStyle: { color: palette.axisPointer, type: 'dashed' },
      },
    },
    legend: {
      top: 4,
      left: 0,
      textStyle: { color: palette.legendText, fontSize: 11 },
      itemWidth: 12,
      itemHeight: 8,
      itemGap: 14,
    },
    xAxis: {
      type: 'value',
      min: 0,
      max: Math.max(maxSecond, 5),
      minInterval: 1,
      axisLine: { lineStyle: { color: palette.axisLine } },
      axisTick: { lineStyle: { color: palette.axisLine } },
      axisLabel: {
        color: palette.axisLabel,
        fontSize: 11,
        formatter: (value: number) => `${value}s`,
      },
      splitLine: {
        show: true,
        lineStyle: { color: palette.splitLineX, type: 'dashed' },
      },
    },
    yAxis: {
      type: 'value',
      name: 'req/s',
      nameTextStyle: { color: palette.axisName, fontSize: 11, padding: [0, 20, 0, 0] },
      min: 0,
      axisLine: { show: false },
      axisLabel: { color: palette.axisLabel, fontSize: 11 },
      splitLine: { lineStyle: { color: palette.splitLineY } },
    },
    series: [
      {
        name: '성공 (success)',
        type: 'bar',
        stack: 'outcomes',
        barMaxWidth: 14,
        itemStyle: { color: 'rgba(16, 185, 129, 0.32)' },
        data: samples.map((s) => [s.second, s.outcomes.success]),
      },
      {
        name: '거절 (rejected)',
        type: 'bar',
        stack: 'outcomes',
        barMaxWidth: 14,
        itemStyle: { color: 'rgba(245, 158, 11, 0.45)' },
        data: samples.map((s) => [s.second, s.outcomes.rejected]),
      },
      {
        name: '경합 (contention)',
        type: 'bar',
        stack: 'outcomes',
        barMaxWidth: 14,
        itemStyle: { color: 'rgba(168, 85, 247, 0.48)' },
        data: samples.map((s) => [s.second, s.outcomes.contention]),
      },
      {
        name: '실패 (failure)',
        type: 'bar',
        stack: 'outcomes',
        barMaxWidth: 14,
        itemStyle: { color: 'rgba(244, 63, 94, 0.65)' },
        data: samples.map((s) => [s.second, s.outcomes.failure]),
      },
      {
        name: '전체 TPS',
        type: 'line',
        smooth: 0.2,
        showSymbol: false,
        lineStyle: { width: 2, color: '#818cf8' },
        itemStyle: { color: '#818cf8' },
        data: samples.map((s) => [s.second, s.tps]),
        markArea: {
          silent: true,
          data: markAreaData,
        },
      },
      {
        name: '성공 TPS',
        type: 'line',
        smooth: 0.2,
        showSymbol: false,
        lineStyle: { width: 2, color: '#34d399' },
        itemStyle: { color: '#34d399' },
        data: samples.map((s) => [s.second, s.successTps]),
      },
    ],
  };
}

function buildLatencyOption(
  samples: MetricSample[],
  markAreaData: MarkAreaData,
  theme: Theme,
): EChartsOption {
  const maxSecond = samples.length > 0 ? samples[samples.length - 1].second + 1 : 10;
  const palette = CHART_PALETTE[theme];

  return {
    backgroundColor: 'transparent',
    animation: false,
    grid: {
      top: 42,
      right: 20,
      bottom: 32,
      left: 52,
    },
    tooltip: {
      trigger: 'axis',
      backgroundColor: palette.tooltipBg,
      borderColor: palette.tooltipBorder,
      textStyle: {
        color: palette.tooltipText,
        fontSize: 12,
      },
      axisPointer: {
        type: 'line',
        lineStyle: { color: palette.axisPointer, type: 'dashed' },
      },
    },
    legend: {
      top: 4,
      left: 0,
      textStyle: { color: palette.legendText, fontSize: 11 },
      itemWidth: 12,
      itemHeight: 8,
      itemGap: 14,
    },
    xAxis: {
      type: 'value',
      min: 0,
      max: Math.max(maxSecond, 5),
      minInterval: 1,
      axisLine: { lineStyle: { color: palette.axisLine } },
      axisTick: { lineStyle: { color: palette.axisLine } },
      axisLabel: {
        color: palette.axisLabel,
        fontSize: 11,
        formatter: (value: number) => `${value}s`,
      },
      splitLine: {
        show: true,
        lineStyle: { color: palette.splitLineX, type: 'dashed' },
      },
    },
    yAxis: {
      type: 'value',
      name: 'ms',
      nameTextStyle: { color: palette.axisName, fontSize: 11, padding: [0, 20, 0, 0] },
      min: 0,
      axisLine: { show: false },
      axisLabel: { color: palette.axisLabel, fontSize: 11 },
      splitLine: { lineStyle: { color: palette.splitLineY } },
    },
    series: [
      {
        name: 'p50',
        type: 'line',
        smooth: 0.2,
        showSymbol: false,
        lineStyle: { width: 1.75, color: '#38bdf8' },
        itemStyle: { color: '#38bdf8' },
        data: samples.map((s) => [s.second, s.latencyMillis.p50 ?? null]),
        markArea: {
          silent: true,
          data: markAreaData,
        },
      },
      {
        name: 'p95',
        type: 'line',
        smooth: 0.2,
        showSymbol: false,
        lineStyle: { width: 2, color: '#fbbf24' },
        itemStyle: { color: '#fbbf24' },
        data: samples.map((s) => [s.second, s.latencyMillis.p95 ?? null]),
      },
      {
        name: 'p99',
        type: 'line',
        smooth: 0.2,
        showSymbol: false,
        lineStyle: { width: 2.25, color: '#fb7185' },
        itemStyle: { color: '#fb7185' },
        areaStyle: {
          color: 'rgba(251, 113, 133, 0.08)',
        },
        data: samples.map((s) => [s.second, s.latencyMillis.p99 ?? null]),
      },
    ],
  };
}

interface EChartCanvasProps {
  option: EChartsOption;
  height: number;
}

function EChartCanvas({ option, height }: EChartCanvasProps) {
  const containerRef = useRef<HTMLDivElement | null>(null);
  const chartRef = useRef<echarts.ECharts | null>(null);

  useEffect(() => {
    const el = containerRef.current;
    if (!el) return;

    const instance = echarts.init(el, undefined, { renderer: 'canvas' });
    chartRef.current = instance;

    const observer = new ResizeObserver(() => {
      instance.resize();
    });
    observer.observe(el);

    return () => {
      observer.disconnect();
      instance.dispose();
      chartRef.current = null;
    };
  }, []);

  useEffect(() => {
    const instance = chartRef.current;
    if (!instance) return;
    instance.setOption(option, { notMerge: true, lazyUpdate: true });
  }, [option]);

  return <div ref={containerRef} style={{ height }} className="w-full" />;
}

export function MetricsChart({
  samples,
  height = 280,
  title = '실시간 시계열 지표',
}: MetricsChartProps) {
  const [activeTab, setActiveTab] = useState<ChartTab>('split');
  const { theme } = useTheme();

  const markAreaData = useMemo(() => buildMarkAreaData(samples, theme), [samples, theme]);
  const throughputOption = useMemo(
    () => buildThroughputOption(samples, markAreaData, theme),
    [samples, markAreaData, theme],
  );
  const latencyOption = useMemo(
    () => buildLatencyOption(samples, markAreaData, theme),
    [samples, markAreaData, theme],
  );

  const presentPhases = useMemo(() => {
    const seen = new Set<Phase>();
    for (const s of samples) {
      seen.add(s.phase);
    }
    return Array.from(seen);
  }, [samples]);

  const hasFault = useMemo(() => samples.some((s) => s.faultActive), [samples]);

  const tabs: Array<{ id: ChartTab; label: string; icon: typeof Layers }> = [
    { id: 'split', label: '분할 보기', icon: Layers },
    { id: 'throughput', label: 'TPS · 응답 분류', icon: Activity },
    { id: 'latency', label: '지연 시간 (ms)', icon: Clock },
  ];

  return (
    <section className="rounded-xl border border-slate-800 bg-slate-900/60 p-5">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h2 className="text-sm font-semibold text-white">{title}</h2>
          <div className="mt-1.5 flex flex-wrap items-center gap-1.5">
            {presentPhases.length > 0 ? (
              presentPhases.map((phase) => (
                <span
                  key={phase}
                  className={`inline-flex items-center rounded border px-1.5 py-0.5 font-mono text-[10px] ${PHASE_META[phase].pillClass}`}
                >
                  {PHASE_META[phase].label}
                </span>
              ))
            ) : (
              <span className="text-xs text-slate-500">구간 데이터 대기 중</span>
            )}
            {hasFault && (
              <span className="inline-flex items-center rounded border border-rose-500/40 bg-rose-500/15 px-1.5 py-0.5 text-[10px] font-medium text-rose-300">
                장애 주입 구간
              </span>
            )}
          </div>
        </div>

        <div
          role="tablist"
          aria-label="차트 보기 전환"
          className="inline-flex rounded-lg border border-slate-800 bg-slate-950/80 p-0.5"
        >
          {tabs.map((tab) => {
            const Icon = tab.icon;
            const isActive = activeTab === tab.id;
            return (
              <button
                key={tab.id}
                type="button"
                role="tab"
                aria-selected={isActive}
                onClick={() => setActiveTab(tab.id)}
                className={`inline-flex items-center gap-1.5 rounded-md px-2.5 py-1.5 text-xs font-medium transition ${
                  isActive
                    ? 'bg-indigo-500/20 text-indigo-200 shadow-sm'
                    : 'text-slate-400 hover:text-slate-200'
                }`}
              >
                <Icon className="h-3.5 w-3.5" />
                {tab.label}
              </button>
            );
          })}
        </div>
      </div>

      {samples.length === 0 ? (
        <div
          style={{ height }}
          className="mt-4 flex flex-col items-center justify-center rounded-lg border border-dashed border-slate-800 bg-slate-950/40 text-center"
        >
          <Activity className="h-5 w-5 text-slate-600" />
          <p className="mt-2 text-xs text-slate-400">
            아직 수신된 1초 지표 샘플이 없습니다. 부하가 시작되면 차트가 갱신됩니다.
          </p>
        </div>
      ) : activeTab === 'split' ? (
        <div className="mt-4 space-y-5">
          <div>
            <div className="mb-1 flex items-center justify-between text-xs text-slate-400">
              <span>TPS · 성공 TPS 및 응답 분류 (req/s)</span>
              <span className="font-mono text-[11px] text-slate-500">{samples.length}s 수집됨</span>
            </div>
            <EChartCanvas option={throughputOption} height={height} />
          </div>
          <div className="border-t border-slate-800/80 pt-4">
            <div className="mb-1 flex items-center justify-between text-xs text-slate-400">
              <span>지연 시간 백분위 (p50 / p95 / p99, ms)</span>
              <span className="font-mono text-[11px] text-slate-500">성공 요청 기준</span>
            </div>
            <EChartCanvas
              option={latencyOption}
              height={Math.max(220, Math.round(height * 0.85))}
            />
          </div>
        </div>
      ) : activeTab === 'throughput' ? (
        <div className="mt-4">
          <EChartCanvas option={throughputOption} height={height} />
        </div>
      ) : (
        <div className="mt-4">
          <EChartCanvas option={latencyOption} height={height} />
        </div>
      )}
    </section>
  );
}
