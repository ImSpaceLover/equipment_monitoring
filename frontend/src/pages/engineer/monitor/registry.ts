// Typed signal registry of the Cobalt workspace: the 18 overview signals (3 groups × 6, in overview order)
// plus the column-only passport field RATED_POWER_MVA. Stable keys are shared with the monitor API.
import { MONITOR_SOURCE_SHORT, paramName, unitLabel } from '../../../utils/labels';
import type { SourceKind } from './types';

export const SIGNAL_KEYS = [
  'TOP_OIL', 'THETA_H', 'AMBIENT', 'THETA_O_CALC', 'ML_PREDICTED', 'E',
  'I_HV', 'U_LV', 'K', 'TAP_POS', 'FANS_ON', 'EVENT_COUNT',
  'ML_RESIDUAL_LEVEL', 'ML_EXCEED_HOURS', 'V', 'L', 'REMAINING_LIFE', 'REMAINING_LIFE_PCT',
] as const;
export type SignalKey = (typeof SIGNAL_KEYS)[number];
export type ColumnKey = SignalKey | 'RATED_POWER_MVA';
export const COLUMN_KEYS: ColumnKey[] = ['RATED_POWER_MVA', ...SIGNAL_KEYS];

export type GroupId = 'temp' | 'load' | 'diag';
export const GROUPS: { id: GroupId; label: string }[] = [
  { id: 'temp', label: 'Температуры и прогноз' },
  { id: 'load', label: 'Нагрузка и режим' },
  { id: 'diag', label: 'Диагностика и ресурс' },
];

/** line = mean trace, step = last/max state, bars = counts (never interpolated). */
export type PlotKind = 'line' | 'step' | 'bars';
export type ValueKind = 'number' | 'boolean';

export interface SignalDef {
  key: ColumnKey;
  group: GroupId | 'passport';
  /** short Russian label used in headers, plot list and editor */
  label: string;
  /** header label in the fleet table when it differs from `label` */
  columnLabel?: string;
  /** expanded Russian name (search, hints) */
  fullName: string;
  /** canonical API unit */
  unit: string;
  /** display unit ('' when the value is dimensionless) */
  unitText: string;
  /** decimal places in the main view */
  precision: number;
  signed?: boolean;
  valueKind: ValueKind;
  source: SourceKind;
  plot: PlotKind | null;
  /** second line of the source hint (measurement or formula) */
  detail: string;
  /** history statistic of a bucket */
  stat: string;
  /** extra search terms (lower case) */
  aliases: string[];
  /** cadence used to describe staleness when the server does not send it */
  hourly?: boolean;
}

const s = (d: SignalDef) => d;

export const SIGNALS: Record<ColumnKey, SignalDef> = {
  TOP_OIL: s({
    key: 'TOP_OIL', group: 'temp', label: 'Масло', fullName: paramName('TOP_OIL'), unit: 'degC', unitText: '°C',
    precision: 1, valueKind: 'number', source: 'asutp', plot: 'line', stat: 'среднее по достоверным минутам',
    detail: 'Температура верхних слоёв масла', aliases: ['масло', 'температура масла', 'верхних слоёв', 'θo', 'top oil'],
  }),
  THETA_H: s({
    key: 'THETA_H', group: 'temp', label: 'Горячая точка', fullName: paramName('THETA_H'), unit: 'degC', unitText: '°C',
    precision: 1, valueKind: 'number', source: 'thermal', plot: 'line', stat: 'среднее',
    detail: 'Тепловая модель обмотки', aliases: ['горячая точка', 'наиболее нагретая', 'обмотка', 'θh', 'ннт'],
  }),
  AMBIENT: s({
    key: 'AMBIENT', group: 'temp', label: 'Воздух', fullName: paramName('AMBIENT'), unit: 'degC', unitText: '°C',
    precision: 1, valueKind: 'number', source: 'asutp', plot: 'line', stat: 'среднее',
    detail: 'Температура наружного воздуха', aliases: ['воздух', 'окружающ', 'наружн', 'θa'],
  }),
  THETA_O_CALC: s({
    key: 'THETA_O_CALC', group: 'temp', label: 'Масло, расчёт', fullName: paramName('THETA_O_CALC'), unit: 'degC',
    unitText: '°C', precision: 1, valueKind: 'number', source: 'thermal', plot: 'line', stat: 'среднее',
    detail: 'Тепловая модель масла', aliases: ['масло', 'расчёт', 'расчетная', 'θo'],
  }),
  ML_PREDICTED: s({
    key: 'ML_PREDICTED', group: 'temp', label: 'Прогноз ML', fullName: paramName('ML_PREDICTED'), unit: 'degC',
    unitText: '°C', precision: 2, valueKind: 'number', source: 'ml', plot: 'line', hourly: true,
    stat: 'среднее по полным часам одной версии модели', detail: 'Почасовой прогноз температуры масла',
    aliases: ['прогноз', 'ml', 'мл', 'модель'],
  }),
  E: s({
    key: 'E', group: 'temp', label: 'Отклонение E', fullName: 'Отклонение измеренной температуры масла от прогноза ML',
    unit: 'degC', unitText: '°C', precision: 2, signed: true, valueKind: 'number', source: 'ml', plot: 'line', hourly: true,
    stat: 'среднее почасовых отклонений', detail: 'Среднее за час измеренное масло − прогноз ML',
    aliases: ['отклонение', 'расхождение', 'остаток', 'ошибка', 'e', 'ml'],
  }),
  I_HV: s({
    key: 'I_HV', group: 'load', label: 'Ток ВН', fullName: paramName('I_HV'), unit: 'A', unitText: unitLabel('A'),
    precision: 0, valueKind: 'number', source: 'asutp', plot: 'line', stat: 'среднее',
    detail: 'Ток обмотки высшего напряжения', aliases: ['ток', 'вн', 'нагрузка'],
  }),
  U_LV: s({
    key: 'U_LV', group: 'load', label: 'Напряжение НН', fullName: paramName('U_LV'), unit: 'kV', unitText: unitLabel('kV'),
    precision: 2, valueKind: 'number', source: 'asutp', plot: 'line', stat: 'среднее',
    detail: 'Напряжение на стороне низшего напряжения', aliases: ['напряжение', 'нн'],
  }),
  K: s({
    key: 'K', group: 'load', label: 'Загрузка K', fullName: 'Коэффициент загрузки K', unit: 'ratio', unitText: '',
    precision: 2, valueKind: 'number', source: 'derived', plot: 'line', stat: 'среднее',
    detail: 'Ток ВН / номинальный ток ВН', aliases: ['загрузка', 'коэффициент загрузки', 'k', 'нагрузка'],
  }),
  TAP_POS: s({
    key: 'TAP_POS', group: 'load', label: 'Положение РПН', fullName: paramName('TAP_POS'), unit: 'position', unitText: '',
    precision: 0, valueKind: 'number', source: 'asutp', plot: 'step', stat: 'последнее, с числом переключений',
    detail: 'Положение устройства регулирования под нагрузкой', aliases: ['рпн', 'отпайка', 'положение', 'tap'],
  }),
  FANS_ON: s({
    key: 'FANS_ON', group: 'load', label: 'Обдув', fullName: paramName('FANS_ON'), unit: 'bool', unitText: '',
    precision: 0, valueKind: 'boolean', source: 'asutp', plot: 'step', stat: 'последнее, с числом переключений',
    detail: 'Вентиляторы дутья', aliases: ['обдув', 'вентилятор', 'дутьё', 'дутье', 'охлаждение'],
  }),
  EVENT_COUNT: s({
    key: 'EVENT_COUNT', group: 'load', label: 'События АСУ ТП', fullName: 'Число событий АСУ ТП', unit: 'events',
    unitText: '', precision: 0, valueKind: 'number', source: 'asutp', plot: 'bars', stat: 'число событий',
    detail: 'Число различных событий из ленты АСУ ТП за последний завершённый час модели',
    aliases: ['события', 'события асу тп', 'асу тп', 'event'],
  }),
  ML_RESIDUAL_LEVEL: s({
    key: 'ML_RESIDUAL_LEVEL', group: 'diag', label: 'Уровень ML', fullName: paramName('ML_RESIDUAL_LEVEL'), unit: 'level',
    unitText: '', precision: 0, valueKind: 'number', source: 'ml', plot: 'step', hourly: true, stat: 'максимум',
    detail: 'Уровень расхождения 0–4, не зависит от квитирования', aliases: ['уровень', 'уровень ml', 'ml', 'расхождение'],
  }),
  ML_EXCEED_HOURS: s({
    key: 'ML_EXCEED_HOURS', group: 'diag', label: 'Выше порога', fullName: paramName('ML_EXCEED_HOURS'), unit: 'h',
    unitText: unitLabel('h'), precision: 0, valueKind: 'number', source: 'ml', plot: 'step', hourly: true, stat: 'последнее',
    detail: 'Часы с |E| выше порога FIT из последних 6 результатов модели',
    aliases: ['порог', 'fit', 'превышение', 'выше порога', 'ml'],
  }),
  V: s({
    key: 'V', group: 'diag', label: 'Старение V', fullName: paramName('V'), unit: 'ratio', unitText: '',
    precision: 2, valueKind: 'number', source: 'thermal', plot: 'line', stat: 'среднее',
    detail: 'Относительная скорость старения изоляции', aliases: ['старение', 'скорость старения', 'изоляция'],
  }),
  L: s({
    key: 'L', group: 'diag', label: 'Износ L', fullName: paramName('L'), unit: 'min', unitText: unitLabel('min'),
    precision: 0, valueKind: 'number', source: 'thermal', plot: 'line', stat: 'последнее',
    detail: 'Накопленный износ изоляции', aliases: ['износ', 'изоляция'],
  }),
  REMAINING_LIFE: s({
    key: 'REMAINING_LIFE', group: 'diag', label: 'Ресурс, ч', fullName: paramName('REMAINING_LIFE'), unit: 'h',
    unitText: unitLabel('h'), precision: 0, valueKind: 'number', source: 'thermal', plot: 'line', stat: 'последнее',
    detail: 'Остаточный ресурс изоляции в часах', aliases: ['ресурс', 'остаточный ресурс', 'остаток'],
  }),
  REMAINING_LIFE_PCT: s({
    key: 'REMAINING_LIFE_PCT', group: 'diag', label: 'Ресурс, %', columnLabel: 'Остаток ресурса',
    fullName: paramName('REMAINING_LIFE_PCT'), unit: 'pct', unitText: '%', precision: 0, valueKind: 'number',
    source: 'thermal', plot: 'line', stat: 'последнее', detail: 'Остаточный ресурс изоляции, доля опорного срока',
    aliases: ['ресурс', 'остаточный ресурс', 'остаток', 'процент'],
  }),
  RATED_POWER_MVA: s({
    key: 'RATED_POWER_MVA', group: 'passport', label: 'Ном. мощность', fullName: paramName('RATED_POWER_MVA'),
    unit: 'MVA', unitText: unitLabel('MVA'), precision: 0, valueKind: 'number', source: 'passport', plot: null,
    stat: 'действующее значение', detail: 'Номинальная мощность', aliases: ['мощность', 'номинальная', 'паспорт'],
  }),
};

export const signal = (k: ColumnKey) => SIGNALS[k];
export const isSignalKey = (k: unknown): k is SignalKey => typeof k === 'string' && (SIGNAL_KEYS as readonly string[]).includes(k);
export const isColumnKey = (k: unknown): k is ColumnKey => typeof k === 'string' && k in SIGNALS;
export const columnHeader = (k: ColumnKey) => SIGNALS[k].columnLabel ?? SIGNALS[k].label;
export const keysOfGroup = (g: GroupId) => SIGNAL_KEYS.filter((k) => SIGNALS[k].group === g);

export const DEFAULT_COLUMNS: ColumnKey[] = ['RATED_POWER_MVA', 'TOP_OIL', 'THETA_H', 'REMAINING_LIFE_PCT'];
export const ALL_PLOTS: SignalKey[] = [...SIGNAL_KEYS];
export const ML_KEYS: SignalKey[] = ['ML_PREDICTED', 'E', 'ML_RESIDUAL_LEVEL', 'ML_EXCEED_HOURS'];

/** Group order is fixed; order inside a group is the user's. */
export function normalizePlotOrder(keys: readonly SignalKey[]): SignalKey[] {
  const unique = keys.filter((k, i) => keys.indexOf(k) === i);
  return GROUPS.flatMap((g) => unique.filter((k) => SIGNALS[k].group === g.id));
}

/** Source groups offered by the editor's filter. */
export const SOURCE_FILTERS: { value: string; label: string; sources: SourceKind[] }[] = [
  { value: 'asutp', label: MONITOR_SOURCE_SHORT.asutp, sources: ['asutp'] },
  { value: 'calc', label: MONITOR_SOURCE_SHORT.thermal, sources: ['thermal', 'derived'] },
  { value: 'ml', label: MONITOR_SOURCE_SHORT.ml, sources: ['ml'] },
  { value: 'passport', label: MONITOR_SOURCE_SHORT.passport, sources: ['passport', 'protocol', 'manual'] },
];

export function normalizeSearch(q: string): string {
  return q.trim().toLowerCase().replace(/ё/g, 'е').replace(/\s+/g, ' ');
}

/** Russian title, expanded name, parameter code or alias; case and surrounding whitespace ignored. */
export function matchesSignal(k: ColumnKey, query: string): boolean {
  const q = normalizeSearch(query);
  if (!q) return true;
  const d = SIGNALS[k];
  if (d.key.toLowerCase() === q) return true;
  const terms = [d.label, d.columnLabel ?? '', d.fullName, d.key.replace(/_/g, ' '), d.key, ...d.aliases]
    .map((t) => normalizeSearch(t))
    .filter(Boolean);
  // a single letter (K, E) must name the code or an alias exactly, not any word containing it
  if (q.length < 2) return terms.some((t) => t === q);
  return terms.some((t) => t.includes(q));
}

/** Axis quantity of a canonical unit: «Температура, °C», «Ток, А». */
const QUANTITY: Record<string, string> = {
  degC: 'Температура, °C', A: `Ток, ${unitLabel('A')}`, kV: `Напряжение, ${unitLabel('kV')}`, ratio: 'Отношение, о. е.',
  position: 'Положение', bool: 'Состояние', events: 'События, шт.', level: 'Уровень 0–4', h: `Часы, ${unitLabel('h')}`,
  min: `Минуты, ${unitLabel('min')}`, pct: 'Процент, %', MVA: `Мощность, ${unitLabel('MVA')}`,
};
export const quantityLabel = (k: ColumnKey) => QUANTITY[SIGNALS[k].unit] ?? SIGNALS[k].label;

/** Overlays compatible with a temperature metric in the expanded chart (CMP-02), up to four lines. */
export const TEMP_OVERLAYS: SignalKey[] = ['TOP_OIL', 'THETA_O_CALC', 'ML_PREDICTED', 'THETA_H'];
/** Thermal-model keys whose minute has a calculation explanation («Показать расчёт»). */
export const EXPLAINABLE: SignalKey[] = ['THETA_H', 'THETA_O_CALC', 'V', 'L', 'REMAINING_LIFE', 'REMAINING_LIFE_PCT'];
