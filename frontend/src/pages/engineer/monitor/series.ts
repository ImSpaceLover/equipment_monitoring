// Trend overview data: one batched series request for the visible plots, resting values and SVG geometry
// of the miniatures (line / step / bars, gaps break the path, hollow marker for a partial last bucket).
import { formatWithUnit, mskDateTime, mskTime, Range, toMs } from './format';
import { SignalKey, SIGNALS } from './registry';
import type { SeriesDto, SeriesPointDto, SeriesWindowRequest } from './types';

export const OVERVIEW_MAX_POINTS = 240;
export const OVERVIEW_WINDOW = 'A';

/** ONE request for every visible plot of the overview (≤ 18 keys in one window). */
export function overviewRequest(keys: SignalKey[], range: Range): SeriesWindowRequest[] {
  if (!keys.length) return [];
  return [{ id: OVERVIEW_WINDOW, keys: [...keys], from: range.from, to: range.to, maxPoints: OVERVIEW_MAX_POINTS }];
}

/** Request identity: equipment, keys, resolved window and resolution. */
export function requestKey(equipmentId: string, windows: SeriesWindowRequest[]): string {
  return JSON.stringify([equipmentId, windows]);
}

const has = (p: SeriesPointDto) => p.value !== null && p.value !== undefined && Number.isFinite(p.value);

export interface RestingValue {
  text: string;
  /** sample time of the shown value */
  at?: string;
  /** last bucket of the interval is empty */
  gapAtEnd: boolean;
  partial: boolean;
}

/** Last valid value inside the plot's own interval; «—» if the entire range is empty (never the live value). */
export function restingValue(key: SignalKey, s: SeriesDto | undefined): RestingValue {
  const pts = s?.points ?? [];
  for (let i = pts.length - 1; i >= 0; i--) {
    if (has(pts[i])) {
      const v = key === 'FANS_ON' ? pts[i].value === 1 : pts[i].value;
      return { text: formatWithUnit(key, v), at: pts[i].ts, gapAtEnd: i < pts.length - 1, partial: pts[i].quality === 'partial' };
    }
  }
  return { text: '—', gapAtEnd: pts.length > 0, partial: false };
}

export function restingTitle(key: SignalKey, r: RestingValue, s: SeriesDto | undefined): string {
  if (!r.at) return `${SIGNALS[key].label}: нет данных за период`;
  const p = s?.points.find((x) => x.ts === r.at);
  const span = p ? `${mskTime(p.ts)}–${mskTime(p.to)} МСК` : mskDateTime(r.at);
  return `${SIGNALS[key].label}: ${r.text} · интервал ${span}${r.partial ? ' · неполные данные' : ''}${r.gapAtEnd ? ' · в конце периода нет данных' : ''}`;
}

export interface SparkGeometry {
  /** one path per continuous run (gaps break the path) */
  paths: string[];
  /** isolated samples drawn as markers */
  dots: { x: number; y: number }[];
  bars: { x: number; y: number; w: number; h: number }[];
  last: { x: number; y: number; hollow: boolean } | null;
  yMin: number;
  yMax: number;
}

/** Scale points of [from, to) into a width × height box (with 3 px vertical padding). */
export function sparkGeometry(key: SignalKey, s: SeriesDto | undefined, range: Range, width: number, height: number): SparkGeometry {
  const kind = SIGNALS[key].plot ?? 'line';
  const pts = (s?.points ?? []).filter((p) => toMs(p.ts) !== null);
  const a = toMs(range.from)!;
  const b = toMs(range.to)!;
  const span = Math.max(1, b - a);
  const vals = pts.filter(has).map((p) => p.value as number);
  let yMin = vals.length ? Math.min(...vals) : 0;
  let yMax = vals.length ? Math.max(...vals) : 1;
  if (kind === 'bars' || key === 'FANS_ON') yMin = Math.min(0, yMin);
  if (key === 'FANS_ON') yMax = Math.max(1, yMax);
  if (yMax === yMin) { yMax += 1; yMin -= kind === 'bars' ? 0 : 1; }
  const pad = 3;
  const x = (t: number) => ((t - a) / span) * width;
  const y = (v: number) => pad + (1 - (v - yMin) / (yMax - yMin)) * (height - 2 * pad);
  const out: SparkGeometry = { paths: [], dots: [], bars: [], last: null, yMin, yMax };
  if (kind === 'bars') {
    for (const p of pts) {
      if (!has(p)) continue;
      const x0 = x(toMs(p.ts)!);
      const x1 = x(toMs(p.to)!);
      const w = Math.max(1.5, (x1 - x0) * 0.7);
      const top = y(p.value as number);
      out.bars.push({ x: x0 + (x1 - x0 - w) / 2, y: top, w, h: Math.max(0, height - pad - top) });
    }
  } else {
    let run: string[] = [];
    let runStart: { x: number; y: number } | null = null;
    const flush = () => {
      if (run.length === 1 && runStart) out.dots.push(runStart);
      else if (run.length > 1) out.paths.push(run.join(''));
      run = [];
      runStart = null;
    };
    for (const p of pts) {
      if (!has(p)) { flush(); continue; }
      const t0 = toMs(p.ts)!;
      const t1 = toMs(p.to) ?? t0;
      const yy = y(p.value as number);
      if (kind === 'step') {
        const x0 = x(t0);
        const x1 = x(t1);
        run.push(run.length ? `V${r(yy)}H${r(x1)}` : `M${r(x0)},${r(yy)}H${r(x1)}`);
        if (!runStart) runStart = { x: (x0 + x1) / 2, y: yy };
        if (run.length === 1) run.push(''); // a single step bucket is already a segment
      } else {
        const xm = x((t0 + t1) / 2);
        run.push(`${run.length ? 'L' : 'M'}${r(xm)},${r(yy)}`);
        if (!runStart) runStart = { x: xm, y: yy };
      }
    }
    flush();
  }
  for (let i = pts.length - 1; i >= 0; i--) {
    const p = pts[i];
    if (!has(p)) continue;
    const t0 = toMs(p.ts)!;
    const t1 = toMs(p.to) ?? t0;
    out.last = { x: kind === 'step' ? x(t1) : x((t0 + t1) / 2), y: y(p.value as number), hollow: p.quality === 'partial' };
    break;
  }
  return out;
}

const r = (n: number) => Math.round(n * 10) / 10;

/** Three tick labels under each group: start, middle and end of the window in MSK. */
export function axisTicks(range: Range): string[] {
  const a = toMs(range.from)!;
  const b = toMs(range.to)!;
  return [a, (a + b) / 2, b].map((t) => mskTime(t));
}
