import type { EChartsInstance } from 'echarts-for-react';
import ReactEChartsCore from 'echarts-for-react/lib/core';
import * as echarts from 'echarts/core';
import { BarChart, LineChart, ScatterChart } from 'echarts/charts';
import {
  DataZoomComponent,
  GridComponent,
  LegendComponent,
  MarkAreaComponent,
  MarkLineComponent,
  MarkPointComponent,
  TooltipComponent,
} from 'echarts/components';
import { CanvasRenderer } from 'echarts/renderers';

// Every module used by the classic charts and the Cobalt expanded chart is registered explicitly.
echarts.use([
  LineChart, BarChart, ScatterChart, GridComponent, TooltipComponent, LegendComponent, DataZoomComponent, MarkLineComponent,
  MarkAreaComponent, MarkPointComponent, CanvasRenderer,
]);
import { useEffect, useMemo, useState } from 'react';
import type { CSSProperties } from 'react';
import { SeriesPoint } from '../api/endpoints';
import { moscowTime, fmtMsk, PARAM_NAMES } from '../utils/format';

export interface ChartSeries {
  key: string;
  name?: string;
  data: SeriesPoint[];
  yAxis?: number;
  color?: string;
  dashed?: boolean;
  step?: boolean;
}

/** Keeps the canvas width in step with its container (the wrapper's own resize can miss startup changes). */
function useResizeToContainer(chart: EChartsInstance | undefined) {
  useEffect(() => {
    if (!chart) return;
    const observer = new ResizeObserver(([entry]) => {
      const { width, height } = entry.contentRect;
      if (width <= 0 || chart.isDisposed()) return;
      const dw = Math.abs(chart.getWidth() - width) >= 1;
      const dh = height > 0 && Math.abs(chart.getHeight() - height) >= 1;
      if (dw || dh) chart.resize(dh ? { width, height } : { width });
    });
    observer.observe(chart.getDom());
    return () => observer.disconnect();
  }, [chart]);
}

/**
 * Low-level ECharts canvas with a caller-built option (line, step, bars, scatter, legend, zoom, mark lines and
 * areas). Used by the Cobalt expanded chart; `onReady` exposes the instance for pixel ↔ value conversion.
 */
export function ChartCanvas({ option, height = 320, onReady, style }: {
  option: Record<string, unknown>;
  height?: number;
  onReady?: (chart: EChartsInstance) => void;
  style?: CSSProperties;
}) {
  const [chart, setChart] = useState<EChartsInstance>();
  useResizeToContainer(chart);
  return (
    <ReactEChartsCore echarts={echarts} option={option} style={{ height, ...style }} notMerge lazyUpdate={false}
      autoResize={false} onChartReady={(c: EChartsInstance) => { setChart(c); onReady?.(c); }} />
  );
}

/** Line chart over time (model time shown in Moscow time). */
export default function TimeChart({
  series,
  height = 320,
  yNames = ['°C'],
  markLines,
  loading,
}: {
  series: ChartSeries[];
  height?: number;
  yNames?: string[];
  markLines?: { y: number; label: string; color?: string }[];
  loading?: boolean;
}) {
  // The wrapper skips its first resize, which can coincide with a real viewport change during startup.
  const [chart, setChart] = useState<EChartsInstance>();
  useResizeToContainer(chart);

  const option = useMemo(
    () => ({
      animation: false,
      tooltip: {
        trigger: 'axis',
        valueFormatter: (v: unknown) => (typeof v === 'number' ? v.toFixed(2) : String(v ?? '—')),
      },
      legend: { type: 'scroll', top: 0 },
      grid: { left: 50, right: yNames.length > 1 ? 60 : 20, top: 36, bottom: 56 },
      xAxis: {
        type: 'time',
        axisPointer: { label: { formatter: ({ value }: { value: number }) => fmtMsk(value) } },
        axisLabel: { hideOverlap: true, formatter: (v: number) => moscowTime(v).format('DD.MM HH:mm') },
      },
      yAxis: yNames.map((n, i) => ({ type: 'value', name: n, scale: true, position: i === 0 ? 'left' : 'right', splitLine: { show: i === 0 } })),
      dataZoom: [{ type: 'inside' }, { type: 'slider', height: 18, bottom: 8, labelFormatter: (v: number) => fmtMsk(v) }],
      series: series.map((s, idx) => ({
        name: s.name ?? PARAM_NAMES[s.key] ?? s.key,
        type: 'line',
        showSymbol: false,
        connectNulls: false,
        step: s.step ? 'end' : undefined,
        yAxisIndex: Math.min(s.yAxis ?? 0, yNames.length - 1),
        data: s.data,
        lineStyle: { width: 1.6, type: s.dashed ? 'dashed' : 'solid' },
        itemStyle: s.color ? { color: s.color } : undefined,
        markLine:
          idx === 0 && markLines?.length
            ? {
                symbol: 'none',
                silent: true,
                data: markLines.map((m) => ({
                  yAxis: m.y,
                  label: { formatter: m.label, position: 'insideEndTop' },
                  lineStyle: { color: m.color ?? '#f5222d', type: 'dashed' },
                })),
              }
            : undefined,
      })),
    }),
    [series, yNames, markLines],
  );
  return (
    <ReactEChartsCore echarts={echarts} option={option} style={{ height }} notMerge lazyUpdate
      autoResize={false} onChartReady={setChart} showLoading={loading} />
  );
}
