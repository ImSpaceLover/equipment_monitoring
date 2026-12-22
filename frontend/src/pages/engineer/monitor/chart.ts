// ECharts option of the expanded chart (CMP-02): explicit axes so the cursor overlay maps pixels without the
// chart instance; gaps break lines, isolated samples are markers, partial buckets hollow, no smoothing.
import { moscowTime } from '../../../utils/format';
import { formatNumber, toMs } from './format';
import { SignalKey, SIGNALS } from './registry';
import { DAY, offsetLabel } from './time';
import type { SeriesPointDto } from './types';

export const GRID = { left: 70, right: 24, top: 14, bottom: 36 };
export const COLOR_A = '#215bcd';
export const COLOR_B = '#855791';
/** overlay traces: not the state colours (normal, acknowledged, warning, alarm) and not B's plum */
export const OVERLAY_COLORS = ['#00838f', '#5b6b86', '#6f7d1c', '#00636b'];
const MSK = 3 * 3_600_000;

export interface PlotLine {
  id: string;
  name: string;
  key: SignalKey;
  color: string;
  dashed?: boolean;
  marker: 'circle' | 'rect';
  points: SeriesPointDto[];
  /** subtracted from every instant: 0 for model time, the period start for elapsed offsets */
  origin: number;
  kind: 'line' | 'step' | 'bars';
  /** value of a bucket (defaults to `value`): measured hourly mean, recorded FIT, … */
  pick?: (p: SeriesPointDto) => number | null | undefined;
  width?: number;
  /** bars: 0 = left half of the bucket (A), 1 = right half (B) */
  slot?: 0 | 1;
  dotted?: boolean;
}

const num = (v: unknown): number | null => (typeof v === 'number' && Number.isFinite(v) ? v : null);
export const lineValue = (l: PlotLine, p: SeriesPointDto) => num(l.pick ? l.pick(p) : p.value);

/** Nice linear scale with about `count` intervals. */
export function niceScale(min: number, max: number, count = 5): { min: number; max: number; step: number } {
  if (!Number.isFinite(min) || !Number.isFinite(max)) return { min: 0, max: 1, step: 0.2 };
  if (max === min) { max += 1; min -= 1; }
  const raw = (max - min) / count;
  const mag = 10 ** Math.floor(Math.log10(raw));
  const step = [1, 2, 5, 10].map((m) => m * mag).find((s) => s >= raw) ?? 10 * mag;
  return { min: Math.floor(min / step + 1e-9) * step, max: Math.ceil(max / step - 1e-9) * step, step };
}

/** Y domain over every visible line (one shared scale for A and B); bars and switches include 0. */
export function yDomain(key: SignalKey, lines: PlotLine[]): { min: number; max: number; step: number } {
  if (key === 'FANS_ON') return { min: 0, max: 1, step: 1 };
  if (key === 'ML_RESIDUAL_LEVEL') return { min: 0, max: 4, step: 1 };
  const vals = lines.flatMap((l) => l.points.map((p) => lineValue(l, p)).filter((v): v is number => v !== null));
  if (!vals.length) return niceScale(0, 1);
  let lo = Math.min(...vals);
  let hi = Math.max(...vals);
  if (lines.some((l) => l.kind === 'bars') || key === 'ML_EXCEED_HOURS' || key === 'TAP_POS') lo = Math.min(0, lo);
  const pad = (hi - lo) * 0.1;
  const s = niceScale(lo - (lo === 0 ? 0 : pad), hi + pad);
  if (SIGNALS[key].precision === 0 && s.step < 1) return niceScale(Math.floor(lo), Math.ceil(hi) || 1, Math.max(1, Math.min(5, Math.ceil(hi - lo))));
  return s;
}

/** X ticks: elapsed offsets from 0, or MSK-aligned model instants. */
export function xTicks(min: number, max: number, interval: number, offsetMode: boolean): number[] {
  const out: number[] = [];
  // model-time day ticks fall on MSK midnight; hour ticks are the same in UTC and MSK
  const first = !offsetMode && interval >= DAY ? Math.ceil((min + MSK) / interval) * interval - MSK : Math.ceil(min / interval) * interval;
  for (let t = first; t <= max + 1; t += interval) out.push(t);
  return out;
}

export function xLabel(v: number, offsetMode: boolean, span: number): string {
  if (offsetMode) return offsetLabel(v);
  const m = moscowTime(v);
  return span > DAY ? m.format('DD.MM HH:mm') : m.format('HH:mm');
}

function seriesData(l: PlotLine, stepMs: number): unknown[] {
  const pts = l.points.filter((p) => toMs(p.ts) !== null);
  const vals = pts.map((p) => lineValue(l, p));
  const x = (t: number) => t - l.origin;
  const out: unknown[] = [];
  if (l.kind === 'bars') {
    for (let i = 0; i < pts.length; i++) {
      const v = vals[i];
      if (v === null) continue;
      const a = toMs(pts[i].ts)!;
      const w = (toMs(pts[i].to) ?? a + stepMs) - a;
      out.push([x(a + w * (l.slot === 1 ? 0.72 : l.slot === 0 ? 0.28 : 0.5)), v]);
    }
    return out;
  }
  for (let i = 0; i < pts.length; i++) {
    const v = vals[i];
    const a = toMs(pts[i].ts)!;
    const z = toMs(pts[i].to) ?? a + stepMs;
    if (v === null) {
      out.push([x(a), null]);
      continue;
    }
    const isolated = (i === 0 || vals[i - 1] === null) && (i === pts.length - 1 || vals[i + 1] === null);
    const p = pts[i];
    const partial = p.quality === 'partial' || (p.expected != null && Number(p.valid ?? 0) < Number(p.expected));
    const item: Record<string, unknown> = { value: [x(a), v] };
    if (isolated || partial) {
      item.symbol = partial ? (l.marker === 'rect' ? 'emptyRect' : 'emptyCircle') : l.marker;
      item.symbolSize = 7;
    } else item.symbol = 'none';
    out.push(item);
    if (l.kind === 'step' && (i === pts.length - 1 || vals[i + 1] === null)) {
      out.push({ value: [x(z), v], symbol: 'none' });
      out.push([x(z), null]);
    }
  }
  return out;
}

export interface OptionInput {
  key: SignalKey;
  lines: PlotLine[];
  xMin: number;
  xMax: number;
  ticks: number[];
  offsetMode: boolean;
  y: { min: number; max: number; step: number };
  stepMs: number;
  plotWidth: number;
  /** shaded unavailable portions in x coordinates */
  shade: { from: number; to: number; color?: string }[];
  /** model-version changes in x coordinates */
  versions: { x: number; label: string }[];
}

export function buildOption(o: OptionInput): Record<string, unknown> {
  const span = o.xMax - o.xMin;
  const yFmt = (v: number) => {
    if (o.key === 'FANS_ON') return v >= 1 ? 'Вкл.' : 'Выкл.';
    const dec = Math.min(3, Math.max(0, -Math.floor(Math.log10(o.y.step) + 1e-9)));
    return formatNumber(v, dec);
  };
  const barW = Math.max(2, (o.stepMs / Math.max(1, span)) * o.plotWidth * (o.lines.some((l) => l.slot === 1) ? 0.38 : 0.7));
  const series = o.lines.map((l, i) => ({
    id: l.id,
    name: l.name,
    type: l.kind === 'bars' ? 'bar' : 'line',
    data: seriesData(l, o.stepMs),
    connectNulls: false,
    smooth: false,
    showSymbol: true,
    symbol: 'none',
    symbolSize: 7,
    step: l.kind === 'step' ? 'end' : undefined,
    barWidth: l.kind === 'bars' ? barW : undefined,
    barGap: '-100%',
    itemStyle: { color: l.color },
    lineStyle: { color: l.color, width: l.width ?? 2, type: l.dashed ? [6, 4] : l.dotted ? [2, 3] : 'solid' },
    emphasis: { disabled: true },
    silent: true,
    animation: false,
    z: l.id === 'A' ? 5 : 3,
    markArea: i === 0 && o.shade.length ? {
      silent: true,
      itemStyle: { color: '#eef1f6' },
      data: o.shade.map((s) => [{ xAxis: s.from, itemStyle: s.color ? { color: s.color } : undefined }, { xAxis: s.to }]),
    } : undefined,
    markLine: i === 0 && o.versions.length ? {
      silent: true, symbol: 'none',
      lineStyle: { color: '#566882', type: 'dashed', width: 1 },
      label: { formatter: '{b}', position: 'insideEndTop', color: '#566882', fontSize: 12 },
      data: o.versions.map((v) => ({ name: v.label, xAxis: v.x })),
    } : undefined,
  }));
  return {
    animation: false,
    grid: { ...GRID, containLabel: false },
    tooltip: { show: false },
    xAxis: {
      type: 'value', min: o.xMin, max: o.xMax,
      axisLine: { show: false }, axisTick: { show: false }, splitLine: { show: false },
      axisLabel: {
        customValues: o.ticks, hideOverlap: true, color: '#566882', fontFamily: 'IBM Plex Mono, monospace', fontSize: 15, margin: 12,
        formatter: (v: number) => xLabel(v, o.offsetMode, span),
      },
    },
    yAxis: {
      type: 'value', min: o.y.min, max: o.y.max, interval: o.y.step,
      axisLine: { show: false }, axisTick: { show: false },
      splitLine: { lineStyle: { color: '#dae2ef' } },
      axisLabel: { color: '#566882', fontFamily: 'IBM Plex Mono, monospace', fontSize: 15, margin: 12, formatter: yFmt },
    },
    series,
  };
}
