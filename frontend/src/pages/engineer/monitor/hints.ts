// Text of source hints (SEL-02): first line = provenance, second = measurement or formula and time where known.
import { monitorSourceLabel } from '../../../utils/labels';
import { intervalLabel, mskDate, mskTime } from './format';
import { ColumnKey, SIGNALS } from './registry';
import type { MonitorValue } from './types';

/** Default source of a parameter (table headers, plot list, editor). */
export function headerHint(key: ColumnKey, opts: { eventHour?: { from: string; to: string } | null; modelTo?: string | null } = {}): string[] {
  const d = SIGNALS[key];
  if (key === 'EVENT_COUNT') {
    const hour = opts.eventHour ? intervalLabel(opts.eventHour.from, opts.eventHour.to) : null;
    return [
      'Рассчитано системой по ленте событий АСУ ТП',
      hour ? `Число событий за последний завершённый час модели ${hour}` : 'Число событий за последний завершённый час модели',
    ];
  }
  if (key === 'RATED_POWER_MVA') return ['По паспорту или протоколу', `${d.detail} · действует на время модели`];
  // the newest completed minute starts one minute before the exclusive watermark
  const at = opts.modelTo ? ` · ${mskTime(Date.parse(opts.modelTo) - 60_000)} МСК` : '';
  return [monitorSourceLabel(d.source), d.source === 'asutp' ? `${d.detail}${at}` : d.detail];
}

/** Provenance of one concrete value (cell with its own source, passport value, evidence). */
export function valueHint(key: ColumnKey, v: MonitorValue | undefined | null): string[] {
  const d = SIGNALS[key];
  if (!v) return headerHint(key);
  const src = v.source ?? d.source;
  if (key === 'RATED_POWER_MVA') {
    return [monitorSourceLabel(src), `${d.detail}${v.effectiveFrom ? ` · действует с ${mskDate(v.effectiveFrom)}` : ''}`];
  }
  if (v.sourceKey && v.sourceKey !== key) {
    return [monitorSourceLabel(src), 'Нет измерения АСУ ТП · показана расчётная температура'];
  }
  if (src === 'ml') {
    const span = v.ts && v.to ? `Прогноз за ${intervalLabel(v.ts, v.to)}` : d.detail;
    return [monitorSourceLabel(src), `${span}${v.modelVersion ? ` · версия ${v.modelVersion}` : ''}`];
  }
  if (v.ts && v.to) return [monitorSourceLabel(src), `${d.detail} · ${intervalLabel(v.ts, v.to)}`];
  return [monitorSourceLabel(src), `${d.detail}${v.ts ? ` · ${mskTime(v.ts)} МСК` : ''}`];
}

export const STATUS_HINT = [
  'Рассчитано системой по предупреждениям',
  'Показан наибольший уровень активных предупреждений. Квитирование подтверждает просмотр и не снижает уровень ML.',
];
