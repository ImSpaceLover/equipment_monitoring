// Reading A against B at the same elapsed offset (CMP-01/02, DATA-01, DATA-04). Δ = A − B on unrounded values,
// rounded once; percentage points for the resource percentage; state pairs for switches, tap position and ML level.
// Every suppressed difference carries a reason. Pure functions.
import { monitorQualityLabel } from '../../../utils/labels';
import { formatNumber, formatSignalValue, intervalLabel, mskDate, Range, toMs } from './format';
import { SignalKey, SIGNALS } from './registry';
import { offsetClock, offsetOf } from './time';
import type { SeriesDto, SeriesPointDto } from './types';

export type PairResult =
  | { kind: 'delta'; delta: number; text: string }
  | { kind: 'states'; a: string; b: string; text: string }
  | { kind: 'suppressed'; reason: string };

/** Keys whose A/B pair is shown as two states instead of a numeric difference. */
export const STATE_KEYS: SignalKey[] = ['FANS_ON', 'TAP_POS', 'ML_RESIDUAL_LEVEL'];

const has = (p: SeriesPointDto | undefined | null): boolean =>
  !!p && p.value !== null && p.value !== undefined && Number.isFinite(p.value);

export const deltaUnit = (k: SignalKey) => (k === 'REMAINING_LIFE_PCT' ? 'п. п.' : SIGNALS[k].unitText);

/** «+8,5 °C», «−2 п. п.» — rounded once to the signal's display precision. */
export function formatDelta(k: SignalKey, delta: number): string {
  const text = formatNumber(delta, SIGNALS[k].precision, { signed: true });
  const unit = deltaUnit(k);
  return unit ? `${text}\u00a0${unit}` : text;
}

/** «из 5 минут», «из 1 минуты» (genitive after «из»). */
function ofMinutes(n: number): string {
  return n % 10 === 1 && n % 100 !== 11 ? 'минуты' : 'минут';
}

/** Coverage of a bucket: «5 из 5 минут», «3 из 4 ч». Empty when the service did not report counts. */
export function coverageText(k: SignalKey, p: SeriesPointDto | null | undefined): string {
  if (!p || p.expected === undefined || p.expected === null) return '';
  const valid = Math.round(Number(p.valid ?? 0));
  const expected = Math.round(Number(p.expected));
  if (SIGNALS[k].hourly) return `${valid} из ${expected} ч`;
  return `${valid} из ${expected} ${ofMinutes(expected)}`;
}

const incomplete = (p: SeriesPointDto) =>
  p.quality === 'partial' || (p.expected !== undefined && p.expected !== null && Number(p.valid ?? 0) < Number(p.expected));

function versionOf(p: SeriesPointDto): string | null {
  if (p.mixedVersions || p.modelVersion === 'mixed') return 'mixed';
  return p.modelVersion ?? null;
}

/** Why one side cannot take part in a numeric difference, or null. */
function sideReason(k: SignalKey, p: SeriesPointDto | null | undefined, side: 'A' | 'B'): string | null {
  if (!p) return `Нет интервала в периоде ${side}`;
  if (p.edge) return `Неполный час на границе периода ${side}`;
  if (!has(p)) {
    if (p.quality === 'restored' || (p.restoredValue !== null && p.restoredValue !== undefined)) return `В периоде ${side} только восстановленные данные`;
    return `Нет данных в периоде ${side}`;
  }
  if (incomplete(p)) {
    const cov = coverageText(k, p);
    return `Неполный интервал ${side}${cov ? `: ${cov}` : ''}`;
  }
  if (p.quality === 'restored' || Number(p.restored ?? 0) > 0) return `В интервале ${side} есть восстановленные данные`;
  if (p.derived) return `Значение ${side} восстановлено по архиву, а не выдано моделью`;
  if (p.provenance === 'mixed') return `Смешанное происхождение данных в периоде ${side}`;
  if (SIGNALS[k].hourly) {
    if (versionOf(p) === 'mixed') return `В интервале ${side} разные версии ML-модели`;
    if (p.provenance === 'legacy') return `Версия ML-модели за час ${side} не записана`;
  }
  if (p.quality && p.quality !== 'valid') return `Качество ${side}: ${monitorQualityLabel(p.quality)}`;
  return null;
}

export interface PairContext {
  A: Range;
  B: Range;
  seriesA?: SeriesDto | null;
  seriesB?: SeriesDto | null;
}

/**
 * Compare bucket `a` of A with bucket `b` of B. Requires matching relative boundaries and bucket duration, the same
 * step, unit and statistic, complete coverage, valid provenance and (for ML) the same model version.
 */
export function comparePoints(k: SignalKey, a: SeriesPointDto | null | undefined, b: SeriesPointDto | null | undefined, ctx: PairContext): PairResult {
  const ra = sideReason(k, a, 'A');
  if (ra) return { kind: 'suppressed', reason: ra };
  const rb = sideReason(k, b, 'B');
  if (rb) return { kind: 'suppressed', reason: rb };
  const pa = a!;
  const pb = b!;
  const offA = offsetOf(pa.ts, ctx.A.from);
  const offB = offsetOf(pb.ts, ctx.B.from);
  if (offA !== offB) {
    return {
      kind: 'suppressed',
      reason: SIGNALS[k].hourly
        ? `Часы A и B начинаются в разное время от начала периода (${offsetClock(offA)} и ${offsetClock(offB)}). Выровняйте по часам`
        : `Интервалы A и B начинаются в разное время от начала периода (${offsetClock(offA)} и ${offsetClock(offB)})`,
    };
  }
  if (toMs(pa.to)! - toMs(pa.ts)! !== toMs(pb.to)! - toMs(pb.ts)!) return { kind: 'suppressed', reason: 'Интервалы A и B разной длительности' };
  const sa = ctx.seriesA;
  const sb = ctx.seriesB;
  if (sa?.stepSeconds && sb?.stepSeconds && Number(sa.stepSeconds) !== Number(sb.stepSeconds)) return { kind: 'suppressed', reason: 'Разный шаг агрегации в A и B' };
  if (sa?.unit && sb?.unit && sa.unit !== sb.unit) return { kind: 'suppressed', reason: 'Несовместимые единицы измерения' };
  if (sa?.stat && sb?.stat && sa.stat !== sb.stat) return { kind: 'suppressed', reason: 'Разные статистики интервалов' };
  if (SIGNALS[k].hourly) {
    const va = versionOf(pa);
    const vb = versionOf(pb);
    if (va && vb && va !== vb) return { kind: 'suppressed', reason: `Разные версии ML-модели: ${va} в A и ${vb} в B` };
    if (!va !== !vb) return { kind: 'suppressed', reason: 'Версия ML-модели известна только для одного периода' };
  }
  const x = pa.value as number;
  const y = pb.value as number;
  if (STATE_KEYS.includes(k)) {
    const fa = formatSignalValue(k, k === 'FANS_ON' ? x === 1 : x);
    const fb = formatSignalValue(k, k === 'FANS_ON' ? y === 1 : y);
    return { kind: 'states', a: fa, b: fb, text: x === y ? `${fa} в обоих периодах` : `${fa} / ${fb}` };
  }
  const delta = x - y;
  return { kind: 'delta', delta, text: formatDelta(k, delta) };
}

/** The bucket of B at the same elapsed offset as bucket `a` of A ([B.from + u] falls inside it). */
export function counterpart(a: SeriesPointDto, A: Range, B: Range, pointsB: SeriesPointDto[]): SeriesPointDto | null {
  const t = toMs(B.from)! + offsetOf(a.ts, A.from);
  for (const p of pointsB) {
    const s = toMs(p.ts)!;
    const e = toMs(p.to) ?? s;
    if (t >= s && t < e) return p;
  }
  return null;
}

/** Bucket of a series that contains instant `t`. */
export function pointAt(s: SeriesDto | null | undefined, t: number | null): SeriesPointDto | null {
  if (!s || t === null) return null;
  for (const p of s.points) {
    const a = toMs(p.ts)!;
    const z = toMs(p.to) ?? a;
    if (t >= a && t < z) return p;
  }
  return null;
}

/** «10.07.2026 09:00–09:05 МСК»: the actual date and interval of a bucket (never A's date for B). */
export function bucketLabel(p: SeriesPointDto): string {
  return `${mskDate(p.ts)} ${intervalLabel(p.ts, p.to)}`;
}

/** Display value of a bucket with its unit; restored-only buckets show the marked restored value. */
export function pointValueText(k: SignalKey, p: SeriesPointDto | null | undefined): string {
  if (!p) return '—';
  if (has(p)) {
    const v = k === 'FANS_ON' ? p.value === 1 : (p.value as number);
    const t = formatSignalValue(k, v);
    const u = SIGNALS[k].unitText;
    return typeof v === 'boolean' || !u ? t : `${t}\u00a0${u}`;
  }
  if (p.restoredValue !== null && p.restoredValue !== undefined && Number.isFinite(p.restoredValue)) {
    const u = SIGNALS[k].unitText;
    return `${formatSignalValue(k, p.restoredValue)}${u ? '\u00a0' + u : ''} · восстановлено`;
  }
  return '—';
}

/**
 * DATA-04 wording of the exceedance count: «4 ч из 6» only for six consecutive available model hours,
 * otherwise «4 из 5 наблюдений» or «Окно с пропусками». A missing count stays unknown.
 */
export function exceedText(p: Pick<SeriesPointDto, 'value' | 'exceedCount' | 'windowSize' | 'windowContinuous'> | null | undefined): string {
  if (!p) return 'Нет данных';
  const raw = p.exceedCount ?? p.value;
  if (raw === null || raw === undefined || !Number.isFinite(raw)) return 'Число превышений не записано';
  const n = Math.round(Number(raw));
  const size = p.windowSize === null || p.windowSize === undefined ? null : Math.round(Number(p.windowSize));
  if (size === null) return `${n} · размер окна не записан`;
  if (size === 6 && p.windowContinuous === true) return `${n} ч из 6`;
  if (p.windowContinuous === false) return `Окно с пропусками · ${n} из ${size} наблюдений`;
  return `${n} из ${size} наблюдений`;
}

/** Hover / readout lines for one bucket: interval, statistic, value, source, quality and coverage. */
export function pointLines(k: SignalKey, p: SeriesPointDto | null, s: SeriesDto | null | undefined, sourceLabel: string): string[] {
  if (!p) return ['Нет интервала'];
  const out = [bucketLabel(p)];
  const val = pointValueText(k, p);
  out.push(`${statLabel(k, s)} ${val}`);
  const q = has(p) ? monitorQualityLabel(p.quality) : p.quality === 'restored' ? 'восстановлено' : 'нет данных';
  const cov = coverageText(k, p);
  out.push([sourceLabel, q, cov].filter(Boolean).join(' · '));
  if (k === 'ML_EXCEED_HOURS') out.push(exceedText(p));
  if (p.modelVersion) out.push(`Версия модели ${p.modelVersion === 'mixed' ? 'разные' : p.modelVersion}`);
  if (p.changeCount) out.push(`Переключений в интервале: ${Math.round(Number(p.changeCount))}`);
  return out;
}

const STAT: Record<string, string> = { mean: 'Среднее', last: 'Последнее', max: 'Максимум', count: 'Число' };
/** «Среднее», «Последнее», «Максимум», «Число». */
export function statLabel(k: SignalKey, s?: SeriesDto | null): string {
  const st = s?.stat ?? ({ line: 'mean', step: 'last', bars: 'count' } as Record<string, string>)[SIGNALS[k].plot ?? 'line'];
  if (k === 'ML_RESIDUAL_LEVEL') return STAT.max;
  return STAT[st] ?? 'Значение';
}

// ---------- limit guides (CMP-02) ----------

const HOUR_MS = 3_600_000;

/**
 * FIT recorded for this model hour, or null. Only a one-hour point with its own `fit` counts: the current model's
 * threshold is never painted over older history, aggregated buckets and mixed-version hours have no guide.
 */
export function recordedFit(p: SeriesPointDto): number | null {
  if (typeof p.fit !== 'number' || !Number.isFinite(p.fit) || p.mixedVersions || p.edge) return null;
  const a = Date.parse(p.ts);
  const z = p.to ? Date.parse(p.to) : a + HOUR_MS;
  return z - a === HOUR_MS ? p.fit : null;
}

/** Summary of the ±FIT guide of a series: hours with and without a recorded FIT and its range. */
export function fitGuide(points: SeriesPointDto[]): { known: number; unknown: number; min: number | null; max: number | null } {
  let known = 0;
  let unknown = 0;
  let min: number | null = null;
  let max: number | null = null;
  for (const x of points) {
    const f = recordedFit(x);
    if (f === null) { unknown++; continue; }
    known++;
    min = min === null ? f : Math.min(min, f);
    max = max === null ? f : Math.max(max, f);
  }
  return { known, unknown, min, max };
}
