// Time math of the investigation workspace (TIME-02..04, CMP-01, DATA-03). Pure functions over UTC instants;
// MSK only for labels and calendar shifts. All ranges are half-open [from, to) and minute-aligned.
import type { Dayjs } from 'dayjs';
import { fromPicker, moscowTime } from '../../../utils/format';
import { durationLabel, mskDateTime, Range, toIso, toMs } from './format';
import type { CompareSpec } from './state';
import type { EquipmentContext, SeriesPointDto } from './types';
import { ML_KEYS, SignalKey, SIGNALS } from './registry';

export const MIN = 60_000;
export const HOUR = 3_600_000;
export const DAY = 86_400_000;
export const MAX_PERIOD_MS = 31 * DAY;
/** rolling presets of «Период»: 6/12/24 h in the header, 48 h and 7 days in the menu */
export const PRESET_DURATIONS = [360, 720, 1440, 2880, 10080];
export const SUPPORTED_STEPS = [60, 300, 900, 1800, 3600, 7200, 14400, 21600, 43200, 86400];
export const OVERVIEW_POINTS = 240;
export const EXPANDED_POINTS = 1200;
export const MAX_ZOOM_STEPS = 10;

export const floorTo = (t: number, unit: number) => Math.floor(t / unit) * unit;
export const ceilTo = (t: number, unit: number) => Math.ceil(t / unit) * unit;
export const durationMs = (r: Range) => toMs(r.to)! - toMs(r.from)!;
export const rangeOf = (from: number, to: number): Range => ({ from: toIso(from), to: toIso(to) });
export const isHourly = (k: SignalKey) => (ML_KEYS as string[]).includes(k);

// ---------- availability (TIME-02) ----------

export interface Bounds {
  /** earliest data instant of any key (inclusive), null when unknown */
  earliest: number | null;
  /** exclusive latest bound: the watermark, else the archive's latest extent */
  latest: number | null;
  /** ML coverage (hourly keys) */
  mlFrom: number | null;
  mlTo: number | null;
}

export function boundsOf(ctx: EquipmentContext | null | undefined, modelTo: string | null): Bounds {
  const ext = Object.entries(ctx?.extents ?? {}).filter(([, v]) => v && toMs(v.from) !== null && toMs(v.to) !== null) as [string, Range][];
  const pick = (keys: [string, Range][], f: 'from' | 'to', agg: (...n: number[]) => number) =>
    keys.length ? agg(...keys.map(([, v]) => toMs(v[f])!)) : null;
  const ml = ext.filter(([k]) => (ML_KEYS as string[]).includes(k));
  const archiveTo = pick(ext, 'to', Math.max);
  return {
    earliest: pick(ext, 'from', Math.min),
    latest: toMs(modelTo) ?? toMs(ctx?.modelTo) ?? archiveTo,
    mlFrom: pick(ml, 'from', Math.min),
    mlTo: pick(ml, 'to', Math.max),
  };
}

export function availabilityText(b: Bounds): string[] {
  const out: string[] = [];
  if (b.earliest !== null || b.latest !== null) {
    out.push(`Данные: ${b.earliest !== null ? `с ${mskDateTime(b.earliest)}` : 'начало неизвестно'} по ${b.latest !== null ? mskDateTime(b.latest) : '—'}`);
  } else out.push('Границы архива неизвестны');
  if (b.mlFrom !== null && b.mlTo !== null) out.push(`Прогноз ML: с ${mskDateTime(b.mlFrom)} по ${mskDateTime(b.mlTo)}`);
  return out;
}

// ---------- exact period (TIME-02) ----------

/** Wall-clock MSK values of two pickers → UTC half-open range (minute precision), in any browser zone. */
export function periodFromPickers(from: Dayjs | null, to: Dayjs | null): { from: number | null; to: number | null } {
  return {
    from: from ? floorTo(fromPicker(from).valueOf(), MIN) : null,
    to: to ? floorTo(fromPicker(to).valueOf(), MIN) : null,
  };
}

/** Inline validation: 1 minute … 31 elapsed days, start before end, end no later than the watermark. */
export function validatePeriod(from: number | null, to: number | null, b: Pick<Bounds, 'latest'>): string | null {
  if (from === null || to === null) return 'Укажите начало и конец периода';
  if (to <= from) return 'Конец периода должен быть позже начала';
  if (to - from < MIN) return 'Период должен быть не короче 1 минуты';
  if (to - from > MAX_PERIOD_MS) return 'Период должен быть не длиннее 31 суток';
  if (b.latest !== null && to > b.latest) return `Конец периода не может быть позже последних данных модели (${mskDateTime(b.latest)})`;
  return null;
}

// ---------- navigation, centring and zoom ----------

export interface Shift { range: Range | null; reason?: string; atLive?: boolean }

/** «Назад»/«Вперёд»: exactly one displayed duration. Disabled beyond history or into future time. */
export function shiftRange(r: Range, dir: -1 | 1, b: Pick<Bounds, 'earliest' | 'latest'>): Shift {
  const a = toMs(r.from)!;
  const z = toMs(r.to)!;
  const d = z - a;
  const from = a + dir * d;
  const to = z + dir * d;
  if (dir > 0 && b.latest !== null && to > b.latest) {
    return { range: null, reason: 'Дальше будущее время модели', atLive: true };
  }
  if (dir < 0 && b.earliest !== null && to <= b.earliest) {
    return { range: null, reason: 'Раньше данных нет' };
  }
  return { range: rangeOf(from, to), atLive: b.latest !== null && to === b.latest };
}

/** A window of `minutes` centred on `center`, minute-aligned, bounded by the archive limits. */
export function centreOn(center: number, minutes: number, b: Pick<Bounds, 'earliest' | 'latest'>): Range {
  const d = minutes * MIN;
  let from = floorTo(center - d / 2, MIN);
  let to = from + d;
  if (b.latest !== null && to > b.latest) {
    to = floorTo(b.latest, MIN);
    from = to - d;
  }
  if (b.earliest !== null && from < b.earliest && (b.latest === null || b.earliest + d <= b.latest)) {
    from = ceilTo(b.earliest, MIN);
    to = from + d;
  }
  return rangeOf(from, to);
}

/** Drag or typed zoom bounds: rounded outward to whole minutes, at least one minute, never past `latest`. */
export function roundOutward(a: number, z: number, latest: number | null): Range | null {
  let from = floorTo(Math.min(a, z), MIN);
  let to = ceilTo(Math.max(a, z), MIN);
  if (to - from < MIN) to = from + MIN;
  if (latest !== null && to > latest) {
    to = floorTo(latest, MIN);
    if (to - from < MIN) from = to - MIN;
  }
  return to > from ? rangeOf(from, to) : null;
}

/** «Выровнять по часам»: whole model hours outward, kept inside `latest`. */
export function alignToHours(r: Range, latest: number | null): Range {
  const from = floorTo(toMs(r.from)!, HOUR);
  let to = ceilTo(toMs(r.to)!, HOUR);
  if (latest !== null && to > latest) to = floorTo(latest, HOUR);
  return rangeOf(from, Math.max(to, from + HOUR));
}

// ---------- comparison windows (CMP-01) ----------

export const COMPARE_LABELS: Record<CompareSpec['preset'], string> = {
  previous: 'Предыдущий период', day: 'На сутки раньше', week: 'На неделю раньше', custom: 'Своё начало B',
};

/** Period B for A: previous = [A.from − D, A.from); day/week = calendar days in MSK; custom = [start, start + D). */
export function compareRange(A: Range, spec: CompareSpec): Range | null {
  const a = toMs(A.from)!;
  const z = toMs(A.to)!;
  const d = z - a;
  switch (spec.preset) {
    case 'previous':
      return rangeOf(a - d, a);
    case 'day':
    case 'week': {
      const n = spec.preset === 'day' ? 1 : 7;
      const from = moscowTime(a).subtract(n, 'day').valueOf();
      const to = moscowTime(z).subtract(n, 'day').valueOf();
      return rangeOf(from, to);
    }
    case 'custom': {
      const s = toMs(spec.customFrom);
      return s === null ? null : rangeOf(floorTo(s, MIN), floorTo(s, MIN) + d);
    }
    default:
      return null;
  }
}

export const overlaps = (A: Range, B: Range) => toMs(B.from)! < toMs(A.to)! && toMs(A.from)! < toMs(B.to)!;

export interface CompareCheck { error: string | null; warning: string | null }

/** Reject identical periods and a B that ends after the watermark; flag overlapping periods. */
export function validateCompare(A: Range, B: Range | null, b: Pick<Bounds, 'latest'>): CompareCheck {
  if (!B) return { error: 'Укажите начало периода B', warning: null };
  if (toMs(A.from) === toMs(B.from) && toMs(A.to) === toMs(B.to)) return { error: 'Периоды A и B совпадают. Выберите другой период B', warning: null };
  if (b.latest !== null && toMs(B.to)! > b.latest) {
    return { error: `Период B закончился бы после последних данных модели (${mskDateTime(b.latest)})`, warning: null };
  }
  return { error: null, warning: overlaps(A, B) ? 'Периоды пересекаются' : null };
}

/**
 * A custom B keeps its start when A's duration changes; the new end must stay valid, else the change is rejected
 * with an explanation. Relative presets always follow A.
 */
export function checkDurationChange(spec: CompareSpec | null, newA: Range, b: Pick<Bounds, 'latest'>): string | null {
  if (!spec || spec.preset !== 'custom') return null;
  const B = compareRange(newA, spec);
  const c = validateCompare(newA, B, b);
  return c.error ? `Нельзя изменить длительность до ${durationLabel(durationMs(newA) / MIN)}: ${lower(c.error)}` : null;
}

const lower = (s: string) => s.charAt(0).toLowerCase() + s.slice(1);

// ---------- resolution (DATA-03) ----------

/** Buckets of [from, to) for `step`: minute steps align from the start; hourly data uses whole UTC hours. */
export function bucketCount(from: number, to: number, stepSeconds: number, hourAligned: boolean): number {
  const s = stepSeconds * 1000;
  if (!hourAligned) return Math.ceil((to - from) / s);
  return Math.max(0, Math.ceil(to / s) - Math.floor(from / s));
}

/**
 * Smallest supported step meeting the point budget, allowing for partial edge buckets. ML keys use at least one
 * hour on whole-hour boundaries. A coarser `atLeast` (engineer's choice) is honoured.
 */
export function chooseStep(r: Range, maxPoints: number, opts: { hourly?: boolean; atLeast?: number } = {}): number {
  const a = toMs(r.from)!;
  const z = toMs(r.to)!;
  const min = Math.max(opts.atLeast ?? 0, opts.hourly ? 3600 : 60);
  for (const s of SUPPORTED_STEPS) {
    if (s < min) continue;
    if (bucketCount(a, z, s, !!opts.hourly || s >= 3600) <= maxPoints) return s;
  }
  return SUPPORTED_STEPS[SUPPORTED_STEPS.length - 1];
}

/** Steps an engineer may choose for this range: the automatic one and every coarser step with ≥ 2 buckets. */
export function stepChoices(r: Range, maxPoints: number, hourly = false): number[] {
  const auto = chooseStep(r, maxPoints, { hourly });
  const d = durationMs(r) / 1000;
  return SUPPORTED_STEPS.filter((s) => s >= auto && (s === auto || d / s >= 2));
}

export function stepLabel(stepSeconds: number): string {
  if (stepSeconds < 3600) return `${stepSeconds / 60} мин`;
  if (stepSeconds < 86400) return `${stepSeconds / 3600} ч`;
  return `${stepSeconds / 86400} сут`;
}

// ---------- cursor and elapsed offsets (TIME-04, CMP-01) ----------

/** Index of the bucket that contains `t` ([ts, to)), −1 if none. */
export function bucketIndexAt(points: SeriesPointDto[], t: number): number {
  let lo = 0;
  let hi = points.length - 1;
  while (lo <= hi) {
    const mid = (lo + hi) >> 1;
    const a = toMs(points[mid].ts)!;
    const z = toMs(points[mid].to) ?? a;
    if (t < a) hi = mid - 1;
    else if (t >= z) lo = mid + 1;
    else return mid;
  }
  return -1;
}

/** Bucket nearest to `t` (cursor snapping on hover). */
export function nearestIndex(points: SeriesPointDto[], t: number): number {
  if (!points.length) return -1;
  const i = bucketIndexAt(points, t);
  if (i >= 0) return i;
  let best = 0;
  let dist = Infinity;
  points.forEach((p, j) => {
    const m = Math.min(Math.abs(toMs(p.ts)! - t), Math.abs((toMs(p.to) ?? toMs(p.ts)!) - t));
    if (m < dist) { dist = m; best = j; }
  });
  return best;
}

const has = (p: SeriesPointDto | undefined) => !!p && p.value !== null && p.value !== undefined && Number.isFinite(p.value);

/** Previous / next valid sample around a cursor that sits in a gap. */
export function neighbourValid(points: SeriesPointDto[], t: number): { prev: SeriesPointDto | null; next: SeriesPointDto | null } {
  let prev: SeriesPointDto | null = null;
  let next: SeriesPointDto | null = null;
  for (const p of points) {
    if (!has(p)) continue;
    const a = toMs(p.ts)!;
    if (a < t && (toMs(p.to) ?? a) <= t) prev = p;
    else if (a > t && !next) next = p;
  }
  return { prev, next };
}

/** Keyboard cursor: ←/→ one displayed bucket, Home/End the first/last bucket. */
export function moveCursor(points: SeriesPointDto[], current: number | null, key: string): number | null {
  if (!points.length) return null;
  if (key === 'Home') return toMs(points[0].ts);
  if (key === 'End') return toMs(points[points.length - 1].ts);
  const i = current === null ? -1 : bucketIndexAt(points, current);
  if (key === 'ArrowRight') return toMs(points[Math.min(points.length - 1, i < 0 ? 0 : i + 1)].ts);
  if (key === 'ArrowLeft') return toMs(points[Math.max(0, i < 0 ? points.length - 1 : i - 1)].ts);
  return current;
}

/** Elapsed offset of an instant from the start of its own period. */
export const offsetOf = (ts: string | number, periodFrom: string | number) => toMs(ts)! - toMs(periodFrom)!;
/** The instant of period B at the same elapsed offset as `tA` in A. */
export const mapToB = (tA: number, A: Range, B: Range) => toMs(B.from)! + (tA - toMs(A.from)!);

/** «+3 ч», «+30 мин», «+1 сут 2 ч» for axis ticks. */
export function offsetLabel(ms: number): string {
  const m = Math.round(ms / MIN);
  if (m === 0) return '+0 ч';
  if (m % 1440 === 0) return `+${m / 1440} сут`;
  if (m % 60 === 0) return `+${m / 60} ч`;
  if (m < 60) return `+${m} мин`;
  return `+${Math.floor(m / 60)} ч ${m % 60} мин`;
}

/** «+03:00», «+1 сут 02:30» for the pinned cursor. */
export function offsetClock(ms: number): string {
  const m = Math.round(ms / MIN);
  const days = Math.floor(m / 1440);
  const rest = m - days * 1440;
  const hh = String(Math.floor(rest / 60)).padStart(2, '0');
  const mm = String(rest % 60).padStart(2, '0');
  return days ? `+${days} сут ${hh}:${mm}` : `+${hh}:${mm}`;
}

const TICKS = [5, 10, 15, 30, 60, 120, 180, 240, 360, 480, 720, 1440, 2880, 10080].map((m) => m * MIN);
/** Tick interval giving at most `max` intervals over a span. */
export function tickInterval(spanMs: number, max = 8): number {
  return TICKS.find((t) => spanMs / t <= max) ?? TICKS[TICKS.length - 1];
}

/** Hourly ML readings need a window of at least one model hour. */
export const hourlyUnavailable = (r: Range | null) => !!r && durationMs(r) < HOUR;

/** Signals that carry an ML hour: never shifted to match a differently aligned reference. */
export const hourAlignedKey = (k: SignalKey) => SIGNALS[k].hourly === true;
