import dayjs from 'dayjs';
import utc from 'dayjs/plugin/utc';
import 'dayjs/locale/ru';

dayjs.extend(utc);
dayjs.locale('ru');

export { dayjs };

export function moscowTime(value?: dayjs.ConfigType) {
  return dayjs.utc(value).utcOffset(3);
}

// DatePicker exposes wall-clock fields in the browser's zone.
export function pickerTime(value?: dayjs.ConfigType) {
  return dayjs(moscowTime(value).format('YYYY-MM-DDTHH:mm:ss.SSS'));
}

export function fromPicker(value: dayjs.Dayjs) {
  return dayjs.utc(value.format('YYYY-MM-DDTHH:mm:ss.SSS') + '+03:00');
}

function timestamp(v: unknown) {
  return moscowTime(typeof v === 'number' ? (v < 1e12 ? v * 1000 : v) : String(v));
}

export function fmtTs(v: unknown, withSeconds = false): string {
  if (v === null || v === undefined || v === '') return '—';
  const d = timestamp(v);
  if (!d.isValid()) return String(v);
  return d.format(withSeconds ? 'DD.MM.YYYY HH:mm:ss' : 'DD.MM.YYYY HH:mm');
}

export function fmtMsk(v: unknown): string {
  if (v === null || v === undefined || v === '') return '—';
  const d = timestamp(v);
  if (!d.isValid()) return String(v);
  return d.format('DD.MM.YYYY HH:mm') + ' МСК';
}

export function fmtDate(v: unknown): string {
  if (!v) return '—';
  const d = dayjs(String(v));
  return d.isValid() ? d.format('DD.MM.YYYY') : String(v);
}

export function fmtNum(v: unknown, digits = 1): string {
  if (v === null || v === undefined || v === '') return '—';
  if (typeof v === 'boolean') return v ? 'да' : 'нет';
  const n = Number(v);
  if (!Number.isFinite(n)) return String(v);
  if (Math.abs(n) >= 1e5) return n.toLocaleString('ru-RU', { maximumFractionDigits: 0 });
  return n.toLocaleString('ru-RU', { minimumFractionDigits: 0, maximumFractionDigits: digits });
}

export function fmtAge(sec: unknown): string {
  if (sec === null || sec === undefined) return '—';
  const s = Number(sec);
  if (!Number.isFinite(s)) return '—';
  if (s < 60) return `${s.toFixed(0)} с`;
  if (s < 3600) return `${Math.floor(s / 60)} мин ${Math.floor(s % 60)} с`;
  if (s < 86400) return `${Math.floor(s / 3600)} ч ${Math.floor((s % 3600) / 60)} мин`;
  return `${Math.floor(s / 86400)} сут`;
}

export const ROLE_NAMES: Record<string, string> = {
  LAB: 'Персонал испытательных лабораторий',
  OPERATOR: 'Оперативный персонал',
  ENGINEER: 'Инженер электроцеха',
  ADMIN: 'Администратор',
  DEMO: 'Демонстрация сценариев',
};

export const ROLE_HOME: Record<string, string> = {
  LAB: '/lab',
  OPERATOR: '/operator',
  ENGINEER: '/engineer',
  ADMIN: '/admin',
  DEMO: '/demo',
};

export const LEVEL_COLORS = ['#52c41a', '#fadb14', '#fa8c16', '#f5222d', '#a8071a'];
export const LEVEL_TAG_COLORS = ['green', 'gold', 'orange', 'red', 'magenta'];

export function levelColor(l: unknown): string {
  const n = Math.max(0, Math.min(4, Number(l) || 0));
  return LEVEL_COLORS[n];
}

export const PARAM_NAMES: Record<string, string> = {
  THETA_H: 'Наиболее нагретая точка θh',
  TOP_OIL: 'Масло (измер.) θo',
  THETA_O_CALC: 'Масло (расч.) θo',
  AMBIENT: 'Воздух θa',
  I_HV: 'Ток ВН',
  U_LV: 'Напряжение НН',
  TAP_POS: 'РПН',
  FANS_ON: 'Вентиляторы',
  V: 'Скорость старения V',
  L: 'Износ L',
  REMAINING_LIFE: 'Остаточный ресурс, ч',
  REMAINING_LIFE_PCT: 'Остаточный ресурс, %',
  ML_RESIDUAL_LEVEL: 'Уровень расхождения ML',
  ML_PREDICTED: 'Прогноз ML',
};
