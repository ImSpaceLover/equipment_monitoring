// Human-readable names for every code the backend sends. The UI never shows raw codes, table or field names:
// anything not listed falls back to a prettified string, never to an internal identifier.
import { moscowTime, fmtDate, fmtNum, fmtTs, fmtMsk } from './format';

/** Equipment code -> display name: TSN-1 -> ТСН-1 (codes stay unchanged in data and API calls). */
export function eqLabel(code: unknown): string {
  if (code === null || code === undefined || code === '') return '—';
  return String(code).replace(/^TSN(?=[-_\s]|\d|$)/i, 'ТСН');
}

/** Replace every equipment code inside a free text (notifications, remarks). */
export function eqInText(text: unknown): string {
  if (text === null || text === undefined) return '';
  return String(text).replace(/\bTSN-(\d+)/g, 'ТСН-$1');
}

// ---------- parameters (table parameter, V3 seed) ----------
export const PARAMETERS: Record<string, { name: string; short?: string; unit?: string }> = {
  I_HV: { name: 'Ток обмотки ВН', short: 'Ток ВН', unit: 'A' },
  U_LV: { name: 'Напряжение НН', unit: 'kV' },
  TAP_POS: { name: 'Положение РПН', short: 'РПН' },
  TOP_OIL: { name: 'Температура верхних слоёв масла', short: 'Масло (измер.) θo', unit: 'degC' },
  AMBIENT: { name: 'Температура наружного воздуха', short: 'Воздух θa', unit: 'degC' },
  FANS_ON: { name: 'Вентиляторы дутья включены', short: 'Вентиляторы' },
  EVENT: { name: 'Событие АСУ ТП' },
  THETA_H: { name: 'Температура наиболее нагретой точки обмотки', short: 'Наиболее нагретая точка θh', unit: 'degC' },
  THETA_O_CALC: { name: 'Расчётная температура верхних слоёв масла', short: 'Масло (расч.) θo', unit: 'degC' },
  V: { name: 'Относительная скорость старения изоляции', short: 'Скорость старения V' },
  L: { name: 'Накопленный износ изоляции', short: 'Износ L', unit: 'min' },
  REMAINING_LIFE: { name: 'Остаточный ресурс изоляции', short: 'Остаточный ресурс, ч', unit: 'h' },
  REMAINING_LIFE_PCT: { name: 'Остаточный ресурс изоляции, доля опорного срока', short: 'Остаточный ресурс, %', unit: '%' },
  ML_PREDICTED: { name: 'Прогноз температуры масла ML-моделью', short: 'Прогноз ML', unit: 'degC' },
  ML_RESIDUAL_LEVEL: { name: 'Уровень расхождения ML-модели', short: 'Уровень расхождения ML' },
  ML_EXCEED_HOURS: { name: 'Число часов превышения порога из последних 6', unit: 'h' },
  RATED_POWER_MVA: { name: 'Номинальная мощность', unit: 'MVA' },
  RATED_VOLTAGE_HV_KV: { name: 'Номинальное напряжение ВН', unit: 'kV' },
  RATED_VOLTAGE_LV_KV: { name: 'Номинальное напряжение НН', unit: 'kV' },
  RATED_CURRENT_HV: { name: 'Номинальный ток обмотки ВН', unit: 'A' },
  COOLING: { name: 'Система охлаждения' },
  R: { name: 'Отношение потерь КЗ к потерям ХХ R' },
  DELTA_THETA_OR: { name: 'Превышение температуры масла над воздухом при номинальном токе Δθor', unit: 'K' },
  H_GR: { name: 'Градиент наиболее нагретой точки H·gr', unit: 'K' },
  X: { name: 'Показатель степени масла x' },
  Y: { name: 'Показатель степени обмотки y' },
  K11: { name: 'Тепловая константа k11' },
  K21: { name: 'Тепловая константа k21' },
  K22: { name: 'Тепловая константа k22' },
  TAU_O: { name: 'Постоянная времени масла τo', unit: 'min' },
  TAU_W: { name: 'Постоянная времени обмотки τw', unit: 'min' },
  DT_MIN: { name: 'Шаг теплового расчёта Δt', unit: 'min' },
  REFERENCE_LIFE_H: { name: 'Опорный срок службы изоляции', unit: 'h' },
  INITIAL_WEAR_MIN: { name: 'Износ изоляции на момент ввода системы', unit: 'min' },
  INSULATION_R: { name: 'Сопротивление изоляции обмоток R60', unit: 'MOhm' },
  TG_DELTA: { name: 'Тангенс угла диэлектрических потерь изоляции', unit: '%' },
  OIL_BREAKDOWN_V: { name: 'Пробивное напряжение масла', unit: 'kV' },
  OIL_MOISTURE: { name: 'Влагосодержание масла', unit: 'g/t' },
  INSULATION_TEMP: { name: 'Температура изоляции при испытании', unit: 'degC' },
  AIR_HUMIDITY: { name: 'Относительная влажность воздуха при испытании', unit: '%' },
};

export function paramName(code: unknown, short = false): string {
  if (code === null || code === undefined || code === '') return '—';
  const p = PARAMETERS[String(code)];
  if (!p) return humanize(String(code));
  return short ? p.short ?? p.name : p.name;
}

// ---------- units ----------
const UNITS: Record<string, string> = {
  degC: '°C', DEGC: '°C', C: '°C', K: 'К', A: 'А', kA: 'кА', V: 'В', kV: 'кВ', MVA: 'МВ·А', kVA: 'кВ·А',
  min: 'мин', h: 'ч', s: 'с', d: 'сут', MOhm: 'МОм', Ohm: 'Ом', 'g/t': 'г/т', '%': '%', mm: 'мм',
};
export function unitLabel(u: unknown): string {
  if (u === null || u === undefined || u === '') return '';
  return UNITS[String(u)] ?? String(u);
}
export function paramUnit(code: unknown): string {
  return unitLabel(PARAMETERS[String(code)]?.unit);
}

// ---------- statuses and enumerations ----------
type Tagged = { text: string; color?: string };
const t = (text: string, color?: string): Tagged => ({ text, color });

export const STATUS: Record<string, Record<string, Tagged>> = {
  equipment: {
    in_service: t('в работе', 'green'), reserve: t('в резерве', 'blue'), repair: t('в ремонте', 'orange'),
    decommissioned: t('выведено из эксплуатации', 'default'),
  },
  protocol: {
    draft: t('черновик', 'blue'), needs_fix: t('требует исправления', 'red'), approved: t('утверждён', 'green'),
    superseded: t('заменён', 'default'),
  },
  report: { draft: t('проект', 'blue'), approved: t('утверждён', 'green') },
  workOrder: {
    issued: t('выдано', 'blue'), open: t('открыто', 'blue'), in_progress: t('в работе', 'gold'),
    done: t('выполнено', 'green'), cancelled: t('отменено', 'default'),
  },
  warning: { active: t('активно', 'red'), acknowledged: t('квитировано', 'blue'), reset: t('сброшено', 'default') },
  failure: {
    open: t('открыт', 'red'), resolved: t('восстановлено, ждёт подтверждения', 'orange'), closed: t('закрыт', 'green'),
  },
  schedule: {
    planned: t('в графике', 'green'), due: t('срок подходит', 'orange'), overdue: t('просрочено', 'red'),
    done: t('выполнено', 'green'),
  },
  channel: { ok: t('норма', 'green'), late: t('задержка', 'orange'), no_data: t('нет данных', 'red') },
  validity: { valid: t('достоверно', 'green'), invalid: t('недостоверно', 'red'), suspect: t('сомнительно', 'orange') },
  validation: { pending: t('проверяется', 'blue'), ok: t('без замечаний', 'green'), remarks: t('есть замечания', 'red') },
  model: { active: t('активна', 'green'), inactive: t('неактивна', 'default'), training: t('обучается', 'blue') },
  job: { queued: t('в очереди', 'blue'), running: t('выполняется', 'blue'), done: t('завершено', 'green'), failed: t('ошибка', 'red') },
  service: { UP: t('работает', 'green'), DOWN: t('недоступен', 'red'), UNKNOWN: t('нет ответа', 'orange') },
};

/** Status label from a vocabulary; unknown values are prettified, never shown as raw codes. */
export function statusLabel(kind: keyof typeof STATUS, v: unknown): Tagged {
  if (v === null || v === undefined || v === '') return { text: '—' };
  return STATUS[kind][String(v)] ?? { text: humanize(String(v)) };
}

export const LAB_NAMES: Record<string, string> = {
  electrical: 'Электротехническая лаборатория',
  chemical: 'Химическая лаборатория',
};
export const labLabel = (v: unknown) => (v ? LAB_NAMES[String(v)] ?? String(v) : '—');

export const SOURCE_NAMES: Record<string, string> = {
  passport: 'паспорт',
  measured: 'измерение',
  calculated: 'расчёт',
  manual: 'ввод вручную',
  test: 'испытание',
  condition: 'условия испытаний',
  memory: 'расчёт в реальном времени',
  database: 'восстановлено из базы данных',
  db: 'восстановлено из базы данных',
  rule: 'уставка',
  ml: 'ML-модель',
  model: 'время модели',
  wall: 'реальное время',
  synthetic: 'синтетические данные',
  measurements: 'накопленные измерения',
};
export const sourceLabel = (v: unknown) => (v ? SOURCE_NAMES[String(v)] ?? humanize(String(v)) : '—');

export const COOLING_NAMES: Record<string, string> = {
  ONAN: 'ONAN — естественное масляное и воздушное',
  ONAF: 'ONAF — естественное масляное, дутьё',
};

export const REASONS: Record<string, string> = {
  RANGE: 'выход за допустимый диапазон',
  RATE: 'недопустимая скорость изменения',
  STUCK: 'залипание (значение не меняется)',
  INCONSISTENT: 'несогласованность с другими параметрами',
  OPC_STATUS: 'признак качества АСУ ТП не «Good»',
  NO_VALID_DATA: 'нет достоверных значений за интервал',
  NO_VALID_MEASUREMENT: 'нет достоверного измерения',
  TEST_CONDITIONS: 'условия испытаний не соответствуют нормам',
  INSTRUMENT_VERIFICATION: 'просрочена поверка средства измерений',
  UNIT_RANGE: 'значение вне допустимого диапазона',
};
export const reasonLabel = (v: unknown) => (v ? REASONS[String(v)] ?? humanize(String(v)) : '—');

export const EVENT_TYPES: Record<string, string> = {
  SHORT_CIRCUIT: 'Сквозное короткое замыкание',
  OTHER: 'Прочее событие АСУ ТП',
};

export const FAILURE_KINDS: Record<string, string> = {
  connection: 'Потеря связи с АСУ ТП',
  channel: 'Нет данных по каналу',
  storage: 'Ошибка записи в базу данных',
  service: 'Сервис недоступен',
  NO_DATA: 'Нет данных',
  RESTORED: 'Связь восстановлена',
  STORAGE_ERROR: 'Ошибка записи в базу данных',
  SERVICE_DOWN: 'Сервис недоступен',
  CONNECTION_LOST: 'Потеря связи',
};
export const failureKindLabel = (v: unknown) => (v ? FAILURE_KINDS[String(v)] ?? humanize(String(v)) : '—');

export const WO_KINDS: Record<string, string> = {
  maintenance: 'Техническое обслуживание',
  extra_test: 'Внеочередные испытания',
  EXTRA_TEST: 'Внеочередные испытания',
  COOLING_CHECK: 'Проверка системы охлаждения',
  OVERDUE_TESTS: 'Проведение просроченных испытаний',
  NORMAL: 'Штатная эксплуатация',
  NONE: 'Штатная эксплуатация',
};
export const woKindLabel = (v: unknown) => (v ? WO_KINDS[String(v)] ?? humanize(String(v)) : '—');

export const TEST_TYPES: Record<string, string> = {
  INSULATION_RESISTANCE: 'Измерение сопротивления изоляции обмоток',
  TG_DELTA: 'Измерение тангенса угла диэлектрических потерь',
  OIL_ANALYSIS: 'Сокращённый анализ трансформаторного масла',
};

export const METHODS: Record<string, string> = {
  IEC60076_7_DIFF: 'Тепловая модель МЭК 60076-7 (разностные уравнения)',
  ML_TOPOIL: 'ML-модель температуры верхних слоёв масла',
};

export const COMPARISON: Record<string, string> = { '>=': '≥', '<=': '≤', '>': '>', '<': '<', '=': '=' };

// ---------- audit ----------
export const AUDIT_ACTIONS: Record<string, string> = {
  LOGIN: 'Вход в систему',
  LOGIN_FAILED: 'Неудачный вход',
  LOGOUT: 'Выход из системы',
  PASSWORD_CHANGE: 'Смена пароля',
  USER_CREATE: 'Создание пользователя',
  USER_UPDATE: 'Изменение пользователя',
  ROLE_CREATE: 'Создание роли',
  ROLE_UPDATE: 'Изменение роли',
  BACKUP: 'Резервное копирование',
  BACKUP_CREATE: 'Резервное копирование',
  SQL_QUERY: 'Чтение данных через SQL',
  SQL_QUERY_FAILED: 'Ошибка запроса SQL',
  BACKUP_DOWNLOAD: 'Скачивание резервной копии',
  CONFIRM_FAILURE: 'Подтверждение устранения сбоя',
  WARNING_ACK: 'Квитирование предупреждения',
  RULE_UPDATE: 'Изменение уставки или правила',
  UPDATE: 'Изменение',
  ADD_TYPE_PARAMETER: 'Добавление параметра типа',
  REMOVE_TYPE_PARAMETER: 'Удаление параметра типа',
  SET_PASSPORT_VALUE: 'Изменение паспортного значения',
  EQUIPMENT_CREATE: 'Создание оборудования',
  EQUIPMENT_UPDATE: 'Изменение оборудования',
  PROTOCOL_CREATE: 'Ввод протокола испытаний',
  PROTOCOL_REVISE: 'Исправление протокола',
  PROTOCOL_VALIDATION: 'Проверка протокола',
  PROTOCOL_APPROVE: 'Утверждение протокола',
  SCHEDULE_NEXT_DATE: 'Перенос срока испытания',
  REPORT_CREATE: 'Формирование отчёта',
  REPORT_APPROVE: 'Утверждение отчёта',
  WORK_ORDER_CREATE: 'Выдача задания на ТО',
  WORK_ORDER_STATUS: 'Изменение статуса задания',
  ML_TRAIN: 'Обучение ML-модели',
  ML_ACTIVATE: 'Активация ML-модели',
  SCENARIO_START: 'Запуск сценария',
  SCENARIO_STOP: 'Остановка сценария',
};
export const auditActionLabel = (v: unknown) => (v ? AUDIT_ACTIONS[String(v)] ?? humanize(String(v)) : '—');

export const OBJECT_TYPES: Record<string, string> = {
  USER: 'Пользователь',
  ROLE: 'Роль',
  PROTOCOL: 'Протокол',
  REPORT: 'Отчёт',
  WORK_ORDER: 'Задание на ТО',
  WARNING: 'Предупреждение',
  FAILURE: 'Сбой ИС',
  SYSTEM_FAILURE: 'Сбой ИС',
  RULE: 'Уставка',
  VALIDITY_RULE: 'Правило достоверности',
  EQUIPMENT: 'Оборудование',
  EQUIPMENT_TYPE: 'Тип оборудования',
  PARAMETER: 'Параметр',
  EQUIPMENT_PARAMETER: 'Паспортное значение',
  SCHEDULE: 'График испытаний',
  EQUIPMENT_TEST_TYPE: 'График испытаний',
  DATABASE: 'База данных',
  BACKUP: 'Резервная копия',
  ML_MODEL: 'ML-модель',
};
export const objectTypeLabel = (v: unknown) => (v ? OBJECT_TYPES[String(v)] ?? humanize(String(v)) : '—');

/** Roles: codes of table role. */
export const ROLE_LABELS: Record<string, string> = {
  LAB: 'Персонал испытательных лабораторий',
  OPERATOR: 'Оперативный персонал',
  ENGINEER: 'Инженер электроцеха',
  ADMIN: 'Администратор',
  DEMO: 'Демонстрация сценариев',
};
export const roleLabel = (v: unknown) => (v ? ROLE_LABELS[String(v)] ?? humanize(String(v)) : '—');

// ---------- values ----------

/** ML model version v20261214052707 -> "от 14.12.2026 05:27". */
export function modelVersionLabel(v: unknown): string {
  if (!v) return '—';
  const m = /^v?(\d{4})(\d{2})(\d{2})(\d{2})(\d{2})(\d{2})?$/.exec(String(v));
  if (!m) return String(v);
  const d = moscowTime(`${m[1]}-${m[2]}-${m[3]}T${m[4]}:${m[5]}:${m[6] ?? '00'}Z`);
  return `от ${d.format('DD.MM.YYYY HH:mm')}`;
}

/** Способ расчёта порога FIT (ml_model.fit_mode): формула ТЗ или калибровка по целевому числу
 *  ложных срабатываний (отклонение от ТЗ, docs/DECISIONS.md пункт 60). */
export const FIT_MODES: Record<string, string> = {
  spec: 'по формуле ТЗ',
  calibrated: 'калиброванный',
};
export const fitModeLabel = (v: unknown) =>
  (v ? FIT_MODES[String(v)] ?? humanize(String(v)) : '—');

/** Как модель получилась при запуске ml-twin (model_status.action): загружена из файла или переобучена. */
export const LOAD_ACTIONS: Record<string, string> = {
  loaded: 'загружена',
  trained: 'переобучена',
};
export const loadActionLabel = (v: unknown) =>
  (v ? LOAD_ACTIONS[String(v)] ?? humanize(String(v)) : '—');

/** Причина загрузки/переобучения модели при запуске (ml-twin model_status.reason, фиксированные коды). */
export const LOAD_REASONS: Record<string, string> = {
  active_model_loaded: 'загружена сохранённая модель',
  no_active_model: 'нет сохранённой модели — переобучена автоматически',
  file_missing: 'файл модели не найден — переобучена автоматически',
  file_unreadable: 'файл модели не читается — переобучена автоматически',
  feature_set_changed: 'изменился набор входных данных модели — переобучена автоматически',
  no_database_latest_file: 'нет файла сохранённой модели — переобучена автоматически',
  manual_retrain: 'переобучена вручную',
};
export const loadReasonLabel = (v: unknown) =>
  (v ? LOAD_REASONS[String(v)] ?? humanize(String(v)) : '—');

/** Last resort for unknown codes: SOME_CODE -> "Some code" (never empty, never the table name). */
export function humanize(s: string): string {
  if (!s) return '—';
  if (/[а-яё]/i.test(s)) return s;
  const words = s
    .replace(/([a-z])([A-Z])/g, '$1 $2')
    .replace(/[_.]+/g, ' ')
    .trim()
    .toLowerCase();
  return words.charAt(0).toUpperCase() + words.slice(1);
}

// ---------- field names of API objects (generic views: report preview, explain, history) ----------
export const FIELD_LABELS: Record<string, string> = {
  table: 'Таблица', rowCount: 'Количество строк',
  equipmentId: 'ТСН', equipmentCode: 'ТСН', equipment: 'Оборудование', equipmentName: 'Наименование',
  ts: 'Время', raisedAt: 'Возникло', ackAt: 'Квитировано', resetAt: 'Сброшено', detectedAt: 'Обнаружено',
  resolvedAt: 'Восстановлено', confirmedAt: 'Подтверждено', createdAt: 'Создан', approvedAt: 'Утверждён',
  generatedAt: 'Сформирован', testDate: 'Дата испытания', nextDate: 'Следующий срок', dueDate: 'Срок',
  periodFrom: 'Период с', periodTo: 'Период по', modelPeriodFrom: 'Период модели с', modelPeriodTo: 'Период модели по',
  from: 'С', to: 'По', level: 'Уровень', maxWarningLevel: 'Макс. уровень предупреждений', source: 'Источник',
  parameterCode: 'Параметр', parameterName: 'Параметр', value: 'Значение', setpoint: 'Уставка', comparison: 'Условие',
  status: 'Статус', revision: 'Редакция', number: 'Номер', kind: 'Вид', text: 'Содержание', reason: 'Основание',
  description: 'Описание', testTypeCode: 'Вид испытания', testTypeName: 'Вид испытания', createdBy: 'Создал',
  approvedBy: 'Утвердил', maxThetaH: 'Макс. θh, °C', maxThetaHAt: 'Момент макс. θh', wearMin: 'Износ за период, мин',
  lStart: 'Износ L в начале, мин', lEnd: 'Износ L в конце, мин', remainingLifeH: 'Остаточный ресурс, ч',
  remainingLifePct: 'Остаточный ресурс, %', warningCount: 'Предупреждений', eventCount: 'Событий АСУ ТП',
  failureCount: 'Сбоев ИС', section: 'Раздел', base: 'Шкала времени', lastModelDay: 'Последние сутки модели',
  eventType: 'Событие', eventTypeName: 'Событие', current: 'Ток', durationS: 'Длительность, с',
  remarks: 'Замечания', message: 'Сообщение', laboratory: 'Лаборатория', instrument: 'Средство измерений',
  connectionName: 'Подключение', channelId: 'Канал', modelVersion: 'Версия ML-модели',
};
export const fieldLabel = (k: string) => FIELD_LABELS[k] ?? humanize(k);

const MODEL_TIME_FIELDS = new Set(['ts', 'raisedAt', 'resetAt', 'maxThetaHAt', 'holdUntil', 'eventTs', 'sourceTs']);
const SECTION_NAMES: Record<string, string> = {
  summary: 'Сводка', warnings: 'Предупреждения', events: 'События АСУ ТП', failures: 'Сбои ИС',
  protocols: 'Протоколы испытаний', overdueTests: 'Просроченные испытания', recommendations: 'Рекомендации',
  workOrders: 'Задания на ТО',
};

/** A value of an API object field, formatted for people (dates, codes, statuses, user objects, numbers). */
export function fmtField(key: string, v: unknown): string {
  if (v === null || v === undefined || v === '') return '—';
  if (Array.isArray(v)) return v.map((x) => fmtField(key, x)).join(', ');
  if (typeof v === 'object') {
    const o = v as Record<string, unknown>;
    return String(o.fullName ?? o.name ?? o.login ?? o.code ?? '—');
  }
  if (typeof v === 'boolean') return v ? 'да' : 'нет';
  if (key === 'equipmentId' || key === 'equipmentCode' || key === 'equipment') return eqLabel(v);
  if (key === 'parameterCode') return paramName(v);
  if (key === 'testTypeCode') return TEST_TYPES[String(v)] ?? String(v);
  if (key === 'kind') return WO_KINDS[String(v)] ?? FAILURE_KINDS[String(v)] ?? humanize(String(v));
  if (key === 'source' || key === 'base' || key === 'thetaOSource') return sourceLabel(v);
  if (key === 'section') return SECTION_NAMES[String(v)] ?? humanize(String(v));
  if (key === 'comparison') return COMPARISON[String(v)] ?? String(v);
  if (key === 'reasonCode' || (key === 'reason' && REASONS[String(v)])) return reasonLabel(v);
  if (key === 'eventType' || key === 'eventTypeCode') return EVENT_TYPES[String(v)] ?? humanize(String(v));
  if (key === 'laboratory') return labLabel(v);
  if (key === 'role') return roleLabel(v);
  if (key === 'modelVersion' || key === 'version') return modelVersionLabel(v);
  if (key === 'method' || key === 'methodCode') return METHODS[String(v)] ?? String(v);
  if (key === 'status' || key.endsWith('Status') || key === 'validity') {
    for (const voc of Object.values(STATUS)) if (voc[String(v)]) return voc[String(v)].text;
    return humanize(String(v));
  }
  if (typeof v === 'number') return fmtNum(v, Math.abs(v) < 10 ? 3 : 2);
  const s = String(v);
  if (/^\d{4}-\d{2}-\d{2}$/.test(s)) return fmtDate(s);
  if (/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}/.test(s)) return MODEL_TIME_FIELDS.has(key) ? fmtMsk(s) : fmtTs(s);
  if (/^[A-Z][A-Z0-9_]{2,}$/.test(s)) {
    return PARAMETERS[s]?.name ?? REASONS[s] ?? EVENT_TYPES[s] ?? WO_KINDS[s] ?? TEST_TYPES[s] ?? METHODS[s] ?? humanize(s);
  }
  return eqInText(s);
}

// ---------- Cobalt monitor (/engineer): provenance, quality and reasons of live values ----------
/** First line of a source hint: who produced the value. */
export const MONITOR_SOURCES: Record<string, string> = {
  asutp: 'Данные из АСУ ТП',
  thermal: 'Рассчитано системой',
  derived: 'Рассчитано системой',
  ml: 'Рассчитано ML-моделью',
  manual: 'Введено вручную',
  passport: 'По паспорту',
  protocol: 'По протоколу',
  unknown: 'Источник не указан',
};
export const monitorSourceLabel = (v: unknown) => MONITOR_SOURCES[String(v ?? 'unknown')] ?? MONITOR_SOURCES.unknown;

/** Short source name for lists (parameter editor, source filter). */
export const MONITOR_SOURCE_SHORT: Record<string, string> = {
  asutp: 'АСУ ТП', thermal: 'Расчёт', derived: 'Расчёт', ml: 'Расчёт ML',
  manual: 'Вручную', passport: 'Паспорт', protocol: 'Протокол', unknown: 'Не указан',
};

export const MONITOR_QUALITY: Record<string, string> = {
  valid: 'достоверно', partial: 'неполные данные', restored: 'восстановлено', invalid: 'недостоверно',
  missing: 'нет данных', warming_up: 'модель накапливает данные', unavailable: 'недоступно',
};
export const monitorQualityLabel = (v: unknown) => (v ? MONITOR_QUALITY[String(v)] ?? humanize(String(v)) : '—');

/** Why a live value is absent or not usable (machine-readable `reason` of the monitor API). */
export const MONITOR_REASONS: Record<string, string> = {
  no_coverage: 'Нет данных за период',
  no_measurement: 'Нет измерения АСУ ТП',
  invalid_measurement: 'Измерение недостоверно',
  stale: 'Данные устарели',
  not_computed: 'Значение не рассчитано',
  no_rated_current: 'Не задан номинальный ток ВН',
  no_event_coverage: 'Нет данных о работе канала событий',
  ml_not_published: 'ML-модель не выдала результат за этот час',
  ml_mixed_versions: 'В интервале разные версии ML-модели',
  no_data: 'Нет данных',
  unavailable: 'Источник данных недоступен',
};
export const monitorReasonLabel = (v: unknown) => (v ? MONITOR_REASONS[String(v)] ?? humanize(String(v)) : 'Нет данных');
