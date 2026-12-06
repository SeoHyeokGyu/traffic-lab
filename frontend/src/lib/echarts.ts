import { BarChart, LineChart } from 'echarts/charts';
import {
  GridComponent,
  LegendComponent,
  MarkAreaComponent,
  TooltipComponent,
} from 'echarts/components';
import * as echarts from 'echarts/core';
import { CanvasRenderer } from 'echarts/renderers';
import type { Theme } from '../context/ThemeContext';

echarts.use([
  BarChart,
  LineChart,
  GridComponent,
  LegendComponent,
  MarkAreaComponent,
  TooltipComponent,
  CanvasRenderer,
]);

export { echarts };

export const CHART_PALETTE: Record<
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
