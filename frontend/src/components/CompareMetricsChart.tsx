import type { EChartsOption } from 'echarts';
import { Activity, Clock } from 'lucide-react';
import { useEffect, useMemo, useRef, useState } from 'react';
import type { MetricSample } from '../api/contract';
import { useTheme } from '../context/ThemeContext';
import { CHART_PALETTE, echarts } from '../lib/echarts';

export interface CompareSeriesItem {
  runId: string;
  label: string;
  samples: MetricSample[];
}

interface CompareMetricsChartProps {
  series: CompareSeriesItem[];
  height?: number;
}

type CompareMetricTab = 'successTps' | 'p99' | 'errorRate';

const SERIES_COLORS = ['#818cf8', '#34d399', '#fbbf24', '#fb7185'];

export function CompareMetricsChart({ series, height = 300 }: CompareMetricsChartProps) {
  const [tab, setTab] = useState<CompareMetricTab>('successTps');
  const { theme } = useTheme();
  const containerRef = useRef<HTMLDivElement | null>(null);
  const chartRef = useRef<echarts.ECharts | null>(null);

  const option = useMemo<EChartsOption>(() => {
    const palette = CHART_PALETTE[theme];
    const maxSecond = series.reduce((max, item) => {
      const last = item.samples[item.samples.length - 1]?.second ?? 0;
      return Math.max(max, last + 1);
    }, 10);

    const yAxisName = tab === 'successTps' ? 'req/s' : tab === 'p99' ? 'ms' : '%';

    return {
      backgroundColor: 'transparent',
      animation: false,
      grid: { top: 44, right: 20, bottom: 32, left: 56 },
      tooltip: {
        trigger: 'axis',
        backgroundColor: palette.tooltipBg,
        borderColor: palette.tooltipBorder,
        textStyle: { color: palette.tooltipText, fontSize: 12 },
        axisPointer: { type: 'line', lineStyle: { color: palette.axisPointer, type: 'dashed' } },
      },
      legend: {
        top: 4,
        left: 0,
        textStyle: { color: palette.legendText, fontSize: 11 },
        itemWidth: 14,
        itemHeight: 8,
        itemGap: 16,
      },
      xAxis: {
        type: 'value',
        min: 0,
        max: maxSecond,
        minInterval: 1,
        axisLine: { lineStyle: { color: palette.axisLine } },
        axisTick: { lineStyle: { color: palette.axisLine } },
        axisLabel: {
          color: palette.axisLabel,
          fontSize: 11,
          formatter: (value: number) => `${value}s`,
        },
        splitLine: { show: true, lineStyle: { color: palette.splitLineX, type: 'dashed' } },
      },
      yAxis: {
        type: 'value',
        name: yAxisName,
        nameTextStyle: { color: palette.axisName, fontSize: 11, padding: [0, 20, 0, 0] },
        min: 0,
        axisLine: { show: false },
        axisLabel: { color: palette.axisLabel, fontSize: 11 },
        splitLine: { lineStyle: { color: palette.splitLineY } },
      },
      series: series.map((item, idx) => {
        const color = SERIES_COLORS[idx % SERIES_COLORS.length];
        return {
          name: item.label,
          type: 'line',
          smooth: 0.2,
          showSymbol: false,
          lineStyle: { width: 2, color },
          itemStyle: { color },
          data: item.samples.map((sample) => {
            if (tab === 'successTps') return [sample.second, sample.successTps];
            if (tab === 'p99') return [sample.second, sample.latencyMillis.p99 ?? null];
            return [sample.second, Number((sample.errorRate * 100).toFixed(2))];
          }),
        };
      }),
    };
  }, [series, tab, theme]);

  useEffect(() => {
    const el = containerRef.current;
    if (!el) return;
    const instance = echarts.init(el, undefined, { renderer: 'canvas' });
    chartRef.current = instance;

    const observer = new ResizeObserver(() => instance.resize());
    observer.observe(el);

    return () => {
      observer.disconnect();
      instance.dispose();
      chartRef.current = null;
    };
  }, []);

  useEffect(() => {
    chartRef.current?.setOption(option, { notMerge: true, lazyUpdate: true });
  }, [option]);

  const tabs: Array<{ id: CompareMetricTab; label: string; icon: typeof Activity }> = [
    { id: 'successTps', label: '성공 TPS', icon: Activity },
    { id: 'p99', label: '지연 p99 (ms)', icon: Clock },
    { id: 'errorRate', label: '에러율 (%)', icon: Activity },
  ];

  return (
    <section className="rounded-xl border border-slate-800 bg-slate-900/60 p-5">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h2 className="text-sm font-semibold text-white">시계열 겹쳐 보기</h2>
          <p className="mt-0.5 text-xs text-slate-400">
            선택한 실험의 1초 단위 지표를 같은 경과 시간 축에서 비교합니다.
          </p>
        </div>

        <div
          role="tablist"
          aria-label="비교 지표 선택"
          className="inline-flex rounded-lg border border-slate-800 bg-slate-950/80 p-0.5"
        >
          {tabs.map((item) => {
            const Icon = item.icon;
            const active = tab === item.id;
            return (
              <button
                key={item.id}
                type="button"
                role="tab"
                aria-selected={active}
                onClick={() => setTab(item.id)}
                className={`inline-flex items-center gap-1.5 rounded-md px-2.5 py-1.5 text-xs font-medium transition ${
                  active
                    ? 'bg-indigo-500/20 text-indigo-200 shadow-sm'
                    : 'text-slate-400 hover:text-slate-200'
                }`}
              >
                <Icon className="h-3.5 w-3.5" />
                {item.label}
              </button>
            );
          })}
        </div>
      </div>

      <div ref={containerRef} style={{ height }} className="mt-4 w-full" />
    </section>
  );
}
