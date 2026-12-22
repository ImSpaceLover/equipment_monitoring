// Trend overview data: one batched series request for the visible plots, resting values and SVG geometry
// of the miniatures (line / step / bars, gaps break the path, hollow marker for a partial last bucket).
import { ApiError } from '../../../api/client';
import { formatWithUnit, mskDateTime, mskTime, Range, toMs } from './format';
import { SignalKey, SIGNALS } from './registry';
import { chooseStep, EXPANDED_POINTS, isHourly } from './time';
import type { MonitorErrorBody, SeriesDto, SeriesError, SeriesPointDto, SeriesResponse, SeriesWindowRequest } from './types';

export const OVERVIEW_MAX_POINTS = 240;
export const OVERVIEW_WINDOW = 'A';

/** ONE request for every visible plot of the overview (≤ 18 keys in one window). */
export function overviewRequest(keys: SignalKey[], range: Range): SeriesWindowRequest[] {
  if (!keys.length) return [];
  return [{ id: OVERVIEW_WINDOW, keys: [...keys], from: range.from, to: range.to, maxPoints: OVERVIEW_MAX_POINTS }];
}

/** Request identity: user scope, equipment, keys, resolved windows, resolution and comparison. */
export function requestKey(equipmentId: string, windows: SeriesWindowRequest[], userId = ''): string {
  return JSON.stringify([userId, equipmentId, windows]);
}

export const COMPARE_WINDOW = 'B';

export interface SeriesPairLike { windowId: string; key: string }

/** Where the overview finds the A and B series of one plot. */
export interface PlotSource { a: string; b: string | null; range: Range; compare: Range | null }

/**
 * Overview plan: linked plots share window A (and B with `compareTo`), each chart with its own period gets its own
 * window; identical local windows are grouped. ≤ 240 buckets per miniature.
 */
export function overviewPlan(
  plots: SignalKey[],
  global: { range: Range | null; compare: Range | null },
  local: Partial<Record<SignalKey, { range: Range | null; compare: Range | null }>>,
): { windows: SeriesWindowRequest[]; sources: Partial<Record<SignalKey, PlotSource>> } {
  const windows: SeriesWindowRequest[] = [];
  const sources: Partial<Record<SignalKey, PlotSource>> = {};
  const linked = plots.filter((k) => !local[k]);
  if (global.range && linked.length) {
    windows.push({ id: OVERVIEW_WINDOW, keys: linked, from: global.range.from, to: global.range.to, maxPoints: OVERVIEW_MAX_POINTS });
    if (global.compare) {
      windows.push({ id: COMPARE_WINDOW, compareTo: OVERVIEW_WINDOW, keys: linked, from: global.compare.from, to: global.compare.to, maxPoints: OVERVIEW_MAX_POINTS });
    }
    for (const k of linked) sources[k] = { a: OVERVIEW_WINDOW, b: global.compare ? COMPARE_WINDOW : null, range: global.range, compare: global.compare };
  }
  const groups = new Map<string, { range: Range; compare: Range | null; keys: SignalKey[] }>();
  for (const k of plots) {
    const l = local[k];
    if (!l?.range) continue;
    const id = [l.range.from, l.range.to, l.compare?.from ?? '', l.compare?.to ?? ''].join('|');
    const g = groups.get(id) ?? { range: l.range, compare: l.compare, keys: [] };
    g.keys.push(k);
    groups.set(id, g);
  }
  let n = 0;
  for (const g of groups.values()) {
    n++;
    const a = `L${n}`;
    const b = g.compare ? `LB${n}` : null;
    windows.push({ id: a, keys: g.keys, from: g.range.from, to: g.range.to, maxPoints: OVERVIEW_MAX_POINTS });
    if (b && g.compare) windows.push({ id: b, compareTo: a, keys: g.keys, from: g.compare.from, to: g.compare.to, maxPoints: OVERVIEW_MAX_POINTS });
    for (const k of g.keys) sources[k] = { a, b, range: g.range, compare: g.compare };
  }
  return { windows, sources };
}

export const findSeries = (r: SeriesResponse | null | undefined, windowId: string | null | undefined, key: string) =>
  (windowId ? r?.series.find((s) => s.windowId === windowId && s.key === key) : undefined);
export const findError = (r: SeriesResponse | null | undefined, windowId: string | null | undefined, key: string): SeriesError | undefined =>
  (windowId ? r?.errors?.find((e) => e.windowId === windowId && e.key === key) : undefined);

/**
 * Expanded chart: window A holds the metric and its overlays of the same cadence, a second window the overlays of
 * the other cadence (minute traces next to an hourly forecast), B the metric only with `compareTo` (same step).
 * ≤ 1 200 buckets per series.
 */
export function expandedRequest(main: SignalKey, overlays: SignalKey[], A: Range, B: Range | null, atLeast?: number):
  { windows: SeriesWindowRequest[]; step: number; otherStep: number | null } {
  const hourly = isHourly(main);
  const same = overlays.filter((k) => isHourly(k) === hourly && k !== main);
  const other = overlays.filter((k) => isHourly(k) !== hourly);
  const step = chooseStep(A, EXPANDED_POINTS, { hourly, atLeast });
  const windows: SeriesWindowRequest[] = [
    { id: 'A', keys: [main, ...same], from: A.from, to: A.to, stepSeconds: step, maxPoints: EXPANDED_POINTS },
  ];
  let otherStep: number | null = null;
  if (other.length && !B) {
    otherStep = chooseStep(A, EXPANDED_POINTS, { hourly: !hourly });
    windows.push({ id: 'A2', keys: other, from: A.from, to: A.to, stepSeconds: otherStep, maxPoints: EXPANDED_POINTS });
  }
  if (B) windows.push({ id: 'B', compareTo: 'A', keys: [main], from: B.from, to: B.to, stepSeconds: step, maxPoints: EXPANDED_POINTS });
  return { windows, step, otherStep };
}

/** Localized guidance for a failed series request; never database errors, traces or raw payloads. */
export function seriesErrorText(e: unknown): string {
  if (e instanceof ApiError) {
    const b = (e.body ?? {}) as MonitorErrorBody;
    const ref = b.correlationId ? ` Код обращения ${b.correlationId}.` : '';
    switch (b.code) {
      case 'invalid_window': return `Период не принят сервером: проверьте начало и конец.${ref}`;
      case 'invalid_resolution': return `Шаг не подходит для этого периода: выберите другой шаг.${ref}`;
      case 'too_many_points': return `Слишком подробный запрос: выберите более крупный шаг или короче период.${ref}`;
      case 'too_many_series': return `Слишком много графиков в одном запросе: уменьшите набор.${ref}`;
      case 'unknown_key': return `Параметр недоступен на сервере.${ref}`;
      case 'malformed_request': case 'invalid_request': return `Запрос не принят сервером.${ref}`;
      case 'data_unavailable': return `Источник данных временно недоступен.${ref}`;
      default: break;
    }
    if (e.status === 0) return 'Нет связи с сервером.';
    if (e.status === 429) return `Сервер занят. Повторите немного позже.${ref}`;
    if (e.status === 503) return `Источник данных временно недоступен.${ref}`;
    if (e.status === 422) return `Период или шаг не приняты сервером.${ref}`;
    if (e.status === 404) return 'ТСН не найден или недоступен.';
    if (e.status === 403) return 'Недостаточно прав для просмотра графиков.';
    if (e.status >= 400 && e.status < 500) return `Запрос не принят сервером.${ref}`;
    return `Не удалось загрузить данные.${ref}`;
  }
  return 'Не удалось загрузить данные.';
}

/** Merge a retry response for some (window, key) pairs into the current one. */
export function mergeSeries(base: SeriesResponse, patch: SeriesResponse, pairs: { windowId: string; key: string }[]): SeriesResponse {
  const hit = (w: string, k: string) => pairs.some((p) => p.windowId === w && p.key === k);
  return {
    ...base,
    series: [...base.series.filter((s) => !hit(s.windowId, s.key)), ...patch.series.filter((s) => hit(s.windowId, s.key))],
    errors: [...(base.errors ?? []).filter((e) => !hit(e.windowId, e.key)), ...(patch.errors ?? []).filter((e) => hit(e.windowId, e.key))],
  };
}

/** Subset of the windows for a retry; a B window brings its referenced window along (same grid). */
export function retryWindows(windows: SeriesWindowRequest[], pairs: { windowId: string; key: string }[]): SeriesWindowRequest[] {
  const want = new Map<string, Set<string>>();
  const add = (w: string, k: string) => want.set(w, (want.get(w) ?? new Set()).add(k));
  for (const p of pairs) {
    add(p.windowId, p.key);
    const ref = windows.find((w) => w.id === p.windowId)?.compareTo;
    if (ref) add(ref, p.key);
  }
  return windows.filter((w) => want.has(w.id)).map((w) => ({ ...w, keys: w.keys.filter((k) => want.get(w.id)!.has(k)) }))
    .filter((w) => w.keys.length);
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
/** Shared value domain of several series of one signal (one Y scale for A and B). */
export function valueDomain(key: SignalKey, list: (SeriesDto | undefined | null)[]): [number, number] {
  const kind = SIGNALS[key].plot ?? 'line';
  const vals = list.flatMap((s) => (s?.points ?? []).filter(has).map((p) => p.value as number));
  let yMin = vals.length ? Math.min(...vals) : 0;
  let yMax = vals.length ? Math.max(...vals) : 1;
  if (kind === 'bars' || key === 'FANS_ON') yMin = Math.min(0, yMin);
  if (key === 'FANS_ON') yMax = Math.max(1, yMax);
  if (yMax === yMin) { yMax += 1; yMin -= kind === 'bars' ? 0 : 1; }
  return [yMin, yMax];
}

/**
 * Scale points of [from, to) into a width × height box (with 3 px vertical padding). `shift` moves every bucket by a
 * fixed offset (period B drawn at the elapsed offset of A); `domain` shares the Y scale between A and B.
 */
export function sparkGeometry(key: SignalKey, s: SeriesDto | undefined, range: Range, width: number, height: number,
  opts: { shift?: number; domain?: [number, number] } = {}): SparkGeometry {
  const kind = SIGNALS[key].plot ?? 'line';
  const shift = opts.shift ?? 0;
  const pts = (s?.points ?? []).filter((p) => toMs(p.ts) !== null)
    .map((p) => (shift ? { ...p, ts: new Date(toMs(p.ts)! + shift).toISOString(), to: new Date((toMs(p.to) ?? toMs(p.ts)!) + shift).toISOString() } : p));
  const a = toMs(range.from)!;
  const b = toMs(range.to)!;
  const span = Math.max(1, b - a);
  const [yMin, yMax] = opts.domain ?? valueDomain(key, [s]);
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
