// Current warnings during analysis (ALM-01..03, DATA-04): ordering, evidence wording and the acknowledgement
// state machine. Pure functions; the strip component and hooks wire them to the API.
import { ApiError, isAbortError } from '../../../api/client';
import { compareWarnings, isMlWarning } from '../../../hooks/useWarnings';
import { eqLabel, paramName, paramUnit } from '../../../utils/labels';
import { formatNumber, intervalLabel, mskDateTime, toIso, toMs } from './format';
import type { MlEvidence, MonitorWarning } from './types';

export { compareWarnings };

export function orderWarnings<T extends MonitorWarning>(list: T[]): T[] {
  return [...list].sort(compareWarnings);
}

export interface EvidenceText {
  /** «Температура масла на 1,42 °C выше прогноза ML» */
  title: string;
  /** «11:00–12:00 МСК» — the model hour the evidence belongs to */
  interval?: string;
  /** «Порог 0,79 °C превышен в течение 4 из последних 6 часов» */
  threshold?: string;
  /** coverage note when the window is not six consecutive hours */
  coverage?: string;
}

/**
 * Evidence sentence of a warning. E, FIT and the exceedance count are shown only when they come from the
 * evidence linked to this warning (same TSN and model hour); current values are never copied into it.
 */
export function evidenceText(w: MonitorWarning, ev: MlEvidence | undefined | null): EvidenceText {
  if (!isMlWarning(w)) {
    const unit = paramUnit(w.ruleCode);
    const v = w.value != null ? `${formatNumber(w.value, 1)}${unit ? ' ' + unit : ''}` : null;
    const sp = w.setpoint != null ? `${formatNumber(w.setpoint, 1)}${unit ? ' ' + unit : ''}` : null;
    const name = w.parameterName ?? paramName(w.ruleCode);
    return { title: v && sp ? `${name}: ${v} при уставке ${sp}` : name };
  }
  const linked = ev && (!w.evidenceHour || !ev.hour || toMs(w.evidenceHour) === toMs(ev.hour)) ? ev : null;
  if (!linked) return { title: 'Отклонение температуры масла от прогноза ML' };
  const out: EvidenceText = { title: 'Отклонение температуры масла от прогноза ML' };
  if (typeof linked.E === 'number') {
    const mag = formatNumber(Math.abs(linked.E), 2);
    out.title = linked.E === 0 ? 'Температура масла совпадает с прогнозом ML'
      : `Температура масла на ${mag} °C ${linked.E > 0 ? 'выше' : 'ниже'} прогноза ML`;
  }
  if (linked.hour) {
    const start = toMs(linked.hour)!;
    out.interval = intervalLabel(linked.hour, toIso(start + 3_600_000));
  }
  const fit = typeof linked.fit === 'number' ? `${formatNumber(linked.fit, 2)} °C` : null;
  const n = linked.exceedCount;
  const size = linked.windowSize;
  if (fit && typeof n === 'number' && typeof size === 'number') {
    if (linked.windowContinuous === true && size === 6) {
      out.threshold = `Порог ${fit} превышен в течение ${n} из последних 6 часов`;
    } else if (linked.windowContinuous === false) {
      out.threshold = `Порог ${fit} превышен в ${n} из ${size} наблюдений`;
      out.coverage = 'Окно с пропусками · по последним наблюдениям';
    } else {
      out.threshold = `Порог ${fit} превышен в ${n} из ${size} наблюдений`;
    }
  } else if (fit) {
    out.threshold = `Порог ${fit}`;
    out.coverage = 'Число превышений не записано';
  }
  return out;
}

/** «ТСН-1 · Уровень 3 · возникло 10.07.2026 11:00 МСК» for confirmations and announcements. */
export function warningCaption(w: MonitorWarning): string {
  return `${eqLabel(w.equipmentId)} · уровень ${w.level ?? '—'} · возникло ${mskDateTime(w.raisedAt ?? w.ts)}`;
}

// ---------- acknowledgement state machine (ALM-03) ----------

/** Captured at action time: the request is bound to this warning, unit and displayed level. */
export interface AckTarget { id: number; equipmentId: string; level: number; raisedAt?: string | null }

export type AckEntry =
  | { phase: 'confirm'; target: AckTarget }
  | { phase: 'pending'; target: AckTarget }
  | { phase: 'conflict'; target: AckTarget }
  | { phase: 'reconciling'; target: AckTarget }
  | { phase: 'timeout'; target: AckTarget }
  | { phase: 'failed'; target: AckTarget }
  | { phase: 'done'; target: AckTarget; ackUser?: string | null; ackAt?: string | null };

export interface AckMachine {
  entries: Record<number, AckEntry>;
  /** false after a 403: the action is removed */
  canAck: boolean;
}

export type AckEvent =
  | { type: 'request'; target: AckTarget; historical: boolean }
  | { type: 'confirm'; id: number }
  | { type: 'cancel'; id: number }
  | { type: 'success'; id: number; warning: MonitorWarning }
  | { type: 'failure'; id: number; kind: AckFailure }
  | { type: 'reconciled'; id: number }
  | { type: 'dismiss'; id: number };

export type AckFailure = 'conflict' | 'timeout' | 'forbidden' | 'error';

export const initialAck = (): AckMachine => ({ entries: {}, canAck: true });

const BUSY = new Set(['pending', 'reconciling']);
export const isAckBusy = (m: AckMachine, id: number) => !!m.entries[id] && BUSY.has(m.entries[id].phase);

export function ackReducer(m: AckMachine, e: AckEvent): AckMachine {
  const set = (id: number, entry: AckEntry | null) => {
    const entries = { ...m.entries };
    if (entry) entries[id] = entry;
    else delete entries[id];
    return { ...m, entries };
  };
  const cur = 'id' in e ? m.entries[e.id] : undefined;
  switch (e.type) {
    case 'request': {
      if (!m.canAck || isAckBusy(m, e.target.id)) return m;
      return set(e.target.id, { phase: e.historical ? 'confirm' : 'pending', target: e.target });
    }
    case 'confirm':
      return cur?.phase === 'confirm' ? set(e.id, { phase: 'pending', target: cur.target }) : m;
    case 'cancel':
      return cur?.phase === 'confirm' ? set(e.id, null) : m;
    case 'success':
      if (!cur || cur.phase !== 'pending') return m;
      return set(e.id, { phase: 'done', target: cur.target, ackUser: e.warning.ackUser, ackAt: e.warning.ackAt });
    case 'failure': {
      if (!cur || cur.phase !== 'pending') return m;
      if (e.kind === 'forbidden') {
        const entries = { ...m.entries };
        delete entries[e.id];
        return { entries, canAck: false };
      }
      // 409 → reload the warning, never retry automatically; timeout → reconcile before offering a retry
      if (e.kind === 'conflict') return set(e.id, { phase: 'conflict', target: cur.target });
      if (e.kind === 'timeout') return set(e.id, { phase: 'reconciling', target: cur.target });
      return set(e.id, { phase: 'failed', target: cur.target });
    }
    case 'reconciled':
      return cur?.phase === 'reconciling' ? set(e.id, { phase: 'timeout', target: cur.target }) : m;
    case 'dismiss':
      return cur && !BUSY.has(cur.phase) ? set(e.id, null) : m;
    default:
      return m;
  }
}

export function classifyAckError(e: unknown): AckFailure {
  if (isAbortError(e)) return 'timeout';
  if (e instanceof ApiError) {
    if (e.status === 409) return 'conflict';
    if (e.status === 403) return 'forbidden';
    if (e.status === 0 || e.status === 408 || e.status === 504) return 'timeout';
  }
  return 'error';
}

export const ACK_MESSAGES: Record<string, string> = {
  conflict: 'Уровень или состояние изменились. Проверьте предупреждение',
  reconciling: 'Ответ не получен. Проверяем состояние предупреждения…',
  timeout: 'Ответ сервера не получен. Состояние проверено, можно повторить квитирование',
  failed: 'Не удалось квитировать. Проверьте связь и повторите',
  forbidden: 'Недостаточно прав для квитирования',
};

/** A live (still active, same level) warning may be acknowledged; acknowledged ones are read-only. */
export function canAcknowledge(w: MonitorWarning, available: boolean, m: AckMachine): boolean {
  return available && m.canAck && w.status === 'active' && !isAckBusy(m, w.id);
}
