// Number and time formatting of the Cobalt workspace. Russian grouping and decimal comma, signed values with
// a true minus, model time in Europe/Moscow with «МСК» (24 h, four-digit year), UTC ISO exchange, half-open ranges.
import { moscowTime } from '../../../utils/format';
import { ColumnKey, SIGNALS } from './registry';

export const NBSP = '\u00a0';
/** narrow no-break space used as the thousands separator */
export const GROUP_SEP = '\u202f';
export const MINUS = '\u2212';

/** 1524.4 → «1 524», 10.48 → «10,48», 0.004 (2) → «0,00» (never «−0,00»). */
export function formatNumber(v: number, precision: number, opts: { signed?: boolean } = {}): string {
  if (!Number.isFinite(v)) return '—';
  const fixed = Math.abs(v).toFixed(Math.max(0, precision));
  const isZero = Number(fixed) === 0;
  const [int, frac] = fixed.split('.');
  const grouped = int.replace(/\B(?=(\d{3})+(?!\d))/g, GROUP_SEP);
  const body = frac ? `${grouped},${frac}` : grouped;
  if (isZero) return opts.signed ? `${body}` : body;
  if (v < 0) return MINUS + body;
  return opts.signed ? `+${body}` : body;
}

/** Every stored decimal of the raw value, e.g. 71.4371 → «71,4371». */
export function formatFull(v: number): string {
  if (!Number.isFinite(v)) return '—';
  const str = String(Math.abs(v));
  if (/e/i.test(str)) return formatNumber(v, 6);
  const [int, frac] = str.split('.');
  const grouped = int.replace(/\B(?=(\d{3})+(?!\d))/g, GROUP_SEP);
  return (v < 0 ? MINUS : '') + (frac ? `${grouped},${frac}` : grouped);
}

/** Display text of a value in its main-view precision, without unit. */
export function formatSignalValue(key: ColumnKey, v: number | boolean | null | undefined): string {
  if (v === null || v === undefined) return '—';
  const d = SIGNALS[key];
  if (d.valueKind === 'boolean' || typeof v === 'boolean') return v === true || v === 1 ? 'Вкл.' : 'Выкл.';
  return formatNumber(v, d.precision, { signed: d.signed });
}

/** «71,4 °C», «0,79», «Вкл.» */
export function formatWithUnit(key: ColumnKey, v: number | boolean | null | undefined): string {
  const text = formatSignalValue(key, v);
  const unit = SIGNALS[key].unitText;
  return text === '—' || !unit || typeof v === 'boolean' ? text : `${text}${NBSP}${unit}`;
}

// ---------- time ----------

export function toMs(v: string | number | null | undefined): number | null {
  if (v === null || v === undefined || v === '') return null;
  const t = typeof v === 'number' ? v : Date.parse(v);
  return Number.isFinite(t) ? t : null;
}

/** UTC ISO with Z, minute precision kept as given by the number. */
export function toIso(ms: number): string {
  return new Date(ms).toISOString().replace('.000Z', 'Z');
}

/** «12:00» */
export function mskTime(v: string | number | null | undefined): string {
  const t = toMs(v);
  return t === null ? '—' : moscowTime(t).format('HH:mm');
}

/** «10.07.2026 12:00 МСК» */
export function mskDateTime(v: string | number | null | undefined): string {
  const t = toMs(v);
  return t === null ? '—' : `${moscowTime(t).format('DD.MM.YYYY HH:mm')} МСК`;
}

/** Header stamp «10.07.2026 · 12:00 МСК» */
export function mskStamp(v: string | number | null | undefined): string {
  const t = toMs(v);
  return t === null ? '—' : `${moscowTime(t).format('DD.MM.YYYY')} · ${moscowTime(t).format('HH:mm')} МСК`;
}

/** Short stamp «10.07 · 12:00 МСК» */
export function mskShortStamp(v: string | number | null | undefined): string {
  const t = toMs(v);
  return t === null ? '—' : `${moscowTime(t).format('DD.MM')} · ${moscowTime(t).format('HH:mm')} МСК`;
}

/** Half-open interval label: «11:00–12:00 МСК», across days «09.07.2026 12:00 – 10.07.2026 12:00 МСК». */
export function intervalLabel(from: string | number | null | undefined, to: string | number | null | undefined): string {
  const a = toMs(from);
  const b = toMs(to);
  if (a === null || b === null) return '—';
  const ma = moscowTime(a);
  const mb = moscowTime(b);
  const sameDay = ma.format('YYYY-MM-DD') === mb.format('YYYY-MM-DD')
    || (mb.format('HH:mm') === '00:00' && b - a <= 86_400_000 && mb.subtract(1, 'minute').format('YYYY-MM-DD') === ma.format('YYYY-MM-DD'));
  if (sameDay) return `${ma.format('HH:mm')}–${mb.format('HH:mm')} МСК`;
  return `${ma.format('DD.MM.YYYY HH:mm')} – ${mb.format('DD.MM.YYYY HH:mm')} МСК`;
}

/** Elapsed model time: «45 с», «3 мин», «2 ч 5 мин», «1 сут 2 ч». */
export function formatElapsed(ms: number): string {
  const s = Math.max(0, Math.round(ms / 1000));
  if (s < 60) return `${s} с`;
  const m = Math.floor(s / 60);
  if (m < 60) return `${m} мин`;
  const h = Math.floor(m / 60);
  if (h < 24) return m % 60 ? `${h} ч ${m % 60} мин` : `${h} ч`;
  const d = Math.floor(h / 24);
  return h % 24 ? `${d} сут ${h % 24} ч` : `${d} сут`;
}

export interface Range { from: string; to: string }

/** Rolling window ending at the model watermark: [modelTo − duration, modelTo). */
export function rollingRange(modelTo: string, durationMinutes: number): Range {
  const to = toMs(modelTo)!;
  return { from: toIso(to - durationMinutes * 60_000), to: toIso(to) };
}

/** True when `ts` lies in the half-open range [from, to). */
export function inRange(ts: string | number, r: Range): boolean {
  const t = toMs(ts);
  const a = toMs(r.from);
  const b = toMs(r.to);
  return t !== null && a !== null && b !== null && t >= a && t < b;
}

/** A window of `durationMinutes` centred on `center`, minute-aligned, never ending after `limit`. */
export function centredRange(center: string, durationMinutes: number, limit: string | null): Range {
  const c = toMs(center)!;
  const d = durationMinutes * 60_000;
  let from = Math.floor((c - d / 2) / 60_000) * 60_000;
  let to = from + d;
  const max = toMs(limit);
  if (max !== null && to > max) {
    to = Math.floor(max / 60_000) * 60_000;
    from = to - d;
  }
  return { from: toIso(from), to: toIso(to) };
}

export function durationLabel(minutes: number): string {
  if (minutes % 1440 === 0 && minutes > 2880) return `${minutes / 1440} сут`;
  if (minutes % 60 === 0) return `${minutes / 60} ч`;
  return `${minutes} мин`;
}

/** «01.01.2025» (date in Moscow time) */
export function mskDate(v: string | number | null | undefined): string {
  const t = toMs(v);
  return t === null ? '—' : moscowTime(t).format('DD.MM.YYYY');
}
