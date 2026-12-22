// Display rules for live values (TAB-04, DATA-01/02) and the fleet status cell (ALM-01).
import { eqLabel, monitorQualityLabel, monitorReasonLabel, monitorSourceLabel } from '../../../utils/labels';
import { formatElapsed, formatFull, formatSignalValue, intervalLabel, mskDate, mskDateTime, mskTime, toMs } from './format';
import { ColumnKey, isSignalKey, SIGNALS } from './registry';
import type { MonitorValue, SnapshotRow } from './types';

/** Sort/quality group: current (incl. explicitly marked valid fallback) → stale → invalid/missing. */
export type QualityGroup = 0 | 1 | 2;
const USABLE = new Set(['valid', 'partial', 'restored', undefined, null, '']);

export function qualityGroup(v: MonitorValue | undefined): QualityGroup {
  if (!v || v.value === null || v.value === undefined) return 2;
  if (!USABLE.has(v.quality as string)) return 2;
  return v.stale ? 1 : 0;
}

export type CellState = 'current' | 'fallback' | 'stale' | 'missing';

export interface CellView {
  state: CellState;
  /** main text in display precision, «—» when absent */
  text: string;
  unit: string;
  /** visible marker next to the value: «расчёт», «устарело» */
  badge?: string;
  /** reason shown in place of / next to the value */
  reason?: string;
  /** inspection lines: source, time, quality, full precision */
  details: string[];
}

export function describeCell(key: ColumnKey, v: MonitorValue | undefined, modelTo: string | null): CellView {
  const d = SIGNALS[key];
  const details: string[] = [];
  const source = v?.source ?? d.source;
  details.push(monitorSourceLabel(source));
  if (v?.ts && v?.to) details.push(`Интервал ${intervalLabel(v.ts, v.to)}`);
  else if (v?.ts) details.push(`Время источника ${mskDateTime(v.ts)}`);
  if (v?.effectiveFrom) details.push(`Действует с ${mskDate(v.effectiveFrom)}`);
  if (v?.modelVersion) details.push(`Версия модели ${v.modelVersion}`);
  const group = qualityGroup(v);
  if (group === 2) {
    const reason = v?.reason ? monitorReasonLabel(v.reason)
      : v?.quality && v.quality !== 'valid' ? capital(monitorQualityLabel(v.quality)) : 'Нет данных';
    details.push(reason);
    return { state: 'missing', text: '—', unit: '', reason, details };
  }
  const raw = v!.value as number | boolean;
  const text = formatSignalValue(key, raw);
  const unit = typeof raw === 'boolean' || d.valueKind === 'boolean' ? '' : d.unitText;
  details.push(`Качество: ${monitorQualityLabel(v!.quality ?? 'valid')}`);
  if (typeof raw === 'number') details.push(`Точное значение ${formatFull(raw)}${unit ? ' ' + unit : ''}`);
  if (group === 1) {
    const age = staleAge(v!, modelTo);
    const badge = 'устарело';
    if (age !== null) details.push(`Устарело на ${formatElapsed(age)} времени модели`);
    return { state: 'stale', text, unit, badge, reason: age !== null ? `устарело · ${formatElapsed(age)}` : 'устарело', details };
  }
  if (v!.sourceKey && v!.sourceKey !== key) {
    const isOil = key === 'TOP_OIL';
    const reason = isOil ? 'Нет измерения АСУ ТП · показана расчётная температура'
      : `Показано значение «${isSignalKey(v!.sourceKey) ? SIGNALS[v!.sourceKey].label : v!.sourceKey}»`;
    details.splice(1, 0, reason);
    return { state: 'fallback', text, unit, badge: 'расчёт', reason, details };
  }
  return { state: 'current', text, unit, details };
}

/** Model time elapsed since the end of the sample (ts + `to` when interval). */
export function staleAge(v: MonitorValue, modelTo: string | null): number | null {
  const end = toMs(v.to ?? null) ?? toMs(v.ts ?? null);
  const now = toMs(modelTo);
  if (end === null || now === null) return null;
  const sampleEnd = v.to ? end : end + 60_000;
  return Math.max(0, now - sampleEnd);
}

function capital(s: string) {
  return s.charAt(0).toUpperCase() + s.slice(1);
}

// ---------- status (ALM-01) ----------

export type StatusKind = 'unknown' | 'level' | 'acknowledged' | 'nodata' | 'normal';
export interface StatusView {
  kind: StatusKind;
  level?: number;
  text: string;
  /** secondary line, e.g. «и 1 квитировано» */
  extra?: string;
  /** colour token */
  tone: 'normal' | 'ack' | 'warn' | 'alarm' | 'muted';
  explain: string;
}

/** Fresh data: the unit's last sample ends no more than two minute periods before the watermark. */
export function hasFreshData(row: SnapshotRow, modelTo: string | null): boolean {
  const last = toMs(row.lastSampleTs ?? null);
  const now = toMs(modelTo);
  if (last === null || now === null) return false;
  return now - (last + 60_000) <= 120_000;
}

/**
 * Status cell. `disconnected` (no current response from the server) never yields «В норме»: the last known level stays
 * visible, a quiet unit reads «Нет связи».
 */
export function statusOf(row: SnapshotRow, warningsAvailable: boolean, modelTo: string | null, disconnected = false): StatusView {
  const rule = 'Показан наибольший уровень активных предупреждений. Квитированные учитываются отдельно и не снижают уровень.';
  if (!warningsAvailable || row.activeCount === null || row.acknowledgedCount === null) {
    return { kind: 'unknown', text: 'Неизвестно', tone: 'muted', explain: 'Состояние предупреждений неизвестно. ' + rule };
  }
  const ack = row.acknowledgedCount ?? 0;
  if ((row.activeCount ?? 0) > 0) {
    const level = row.maxActiveLevel ?? 0;
    return {
      kind: 'level', level, text: level ? `Уровень ${level}` : 'Активно', tone: level >= 3 ? 'alarm' : 'warn',
      extra: ack ? `и ${ack} квитировано` : undefined, explain: rule,
    };
  }
  if (ack > 0) return { kind: 'acknowledged', text: 'Квитировано', tone: 'ack', explain: rule };
  if (disconnected) {
    return { kind: 'nodata', text: 'Нет связи', tone: 'muted', explain: `Нет ответа сервера: показано последнее полученное состояние ${eqLabel(row.equipmentId)}. ` + rule };
  }
  if (!hasFreshData(row, modelTo)) {
    return { kind: 'nodata', text: 'Нет свежих данных', tone: 'muted', explain: `Нет актуальных данных ${eqLabel(row.equipmentId)}. ` + rule };
  }
  return { kind: 'normal', text: 'В норме', tone: 'normal', explain: rule };
}

/** Sort rank of the status column: 4 → 3 → 2 → 1 → acknowledged only → normal; unknown handled separately. */
export function statusRank(row: SnapshotRow, warningsAvailable: boolean): number | null {
  if (!warningsAvailable || row.activeCount === null || row.acknowledgedCount === null) return null;
  if ((row.activeCount ?? 0) > 0) return 2 + Math.max(0.5, row.maxActiveLevel ?? 0);
  if ((row.acknowledgedCount ?? 0) > 0) return 2;
  return 1;
}

export const lastSampleText = (row: SnapshotRow) => (row.lastSampleTs ? `Последний отсчёт ${mskTime(row.lastSampleTs)} МСК` : 'Нет отсчётов');
