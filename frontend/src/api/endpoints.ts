// All REST endpoints used by the UI, in one place (adjust paths/shapes here).
import { api, asArray, downloadFile, LoginResponse } from './client';

// ---------- types (all fields optional-tolerant: backends may omit some) ----------
export interface Channel {
  channelId: number;
  equipmentCode?: string;
  parameterCode?: string;
  parameterName?: string;
  unit?: string | null;
  signalAddress?: string;
  lastValue?: number | string | boolean | null;
  lastText?: string | null;
  lastSourceTs?: string | null;
  lastReceivedAt?: string | null;
  ageSeconds?: number | null;
  status?: 'ok' | 'late' | string;
}

export interface Failure {
  id: number;
  kind?: string;
  connectionId?: number | null;
  channelId?: number | null;
  equipmentCode?: string | null;
  parameterCode?: string | null;
  description?: string | null;
  detectedAt?: string | null;
  resolvedAt?: string | null;
  status?: 'open' | 'resolved' | 'closed' | string;
  confirmedBy?: string | null;
}

export interface CommSession {
  id?: number;
  connectionId?: number;
  connectionName?: string;
  address?: string;
  connectedAt?: string | null;
  disconnectedAt?: string | null;
  lastPacketAt?: string | null;
  packetCount?: number | null;
  status?: string;
  [k: string]: unknown;
}

export interface ScheduleItem {
  id: number;
  equipmentCode?: string;
  equipmentName?: string;
  testTypeCode?: string;
  testTypeName?: string;
  laboratory?: string;
  periodMonths?: number;
  lastDate?: string | null;
  nextDate?: string | null;
  status?: string;
  daysLeft?: number | null;
}

export interface TestParam {
  code: string;
  name?: string;
  unit?: string | null;
  normMin?: number | null;
  normMax?: number | null;
  min?: number | null;
  max?: number | null;
}

export interface TestType {
  id: number;
  code: string;
  name: string;
  laboratory?: string;
  requiresSample?: boolean;
  regulation?: string | null;
  clause?: string | null;
  resultParameters?: TestParam[];
  conditionParameters?: TestParam[];
}

export interface Instrument {
  id: number;
  name: string;
  serialNo?: string;
  verifiedUntil?: string;
  expired?: boolean;
}

export interface Remark {
  parameterCode?: string;
  reasonCode?: string;
  message?: string;
}

export interface Protocol {
  id: number;
  number?: string;
  revision?: number;
  equipmentCode?: string;
  equipmentTestTypeId?: number;
  testTypeCode?: string;
  testTypeName?: string;
  testDate?: string;
  status?: 'draft' | 'needs_fix' | 'approved' | string;
  validated?: boolean;
  remarks?: Remark[];
  notes?: Remark[];
  createdBy?: string;
  approvedBy?: string | null;
  approvedAt?: string | null;
  previousId?: number | null;
  instrumentId?: number | null;
  results?: { parameterCode: string; value: number | null }[];
  conditions?: { parameterCode: string; value: number | null }[];
  sample?: { sampleNo?: string; takenAt?: string } | null;
}

export interface ProtocolBody {
  equipmentTestTypeId: number;
  testDate: string;
  instrumentId?: number;
  results: { parameterCode: string; value: number }[];
  conditions: { parameterCode: string; value: number }[];
  sample?: { sampleNo: string; takenAt: string };
}

export interface MlState {
  E?: number | null;
  fit?: number | null;
  level?: number | null;
  modelVersion?: string | null;
  ts?: string | null;
  predicted?: number | null;
  measured?: number | null;
}

export interface EquipmentState {
  code: string;
  name?: string;
  thetaO?: number | null;
  thetaOSource?: string | null;
  thetaH?: number | null;
  V?: number | null;
  L?: number | null;
  remainingLifeH?: number | null;
  remainingLifePct?: number | null;
  ts?: string | null;
  warningLevel?: number | null;
  ml?: MlState | null;
  // live extras from telemetry messages
  telemetry?: Record<string, { value: number | null; validity?: string; ts?: string; reasonCode?: string | null }>;
  ambient?: number | null;
  k?: number | null;
}

export type SeriesPoint = [number, number | null];
export interface ThermalHistory {
  from?: string;
  to?: string;
  /** seconds per chart point (long ranges are averaged) */
  bucketSeconds?: number;
  series: Record<string, SeriesPoint[]>;
}

export interface MlPoint {
  ts: string;
  predicted?: number | null;
  measured?: number | null;
  E?: number | null;
  fit?: number | null;
  level?: number | null;
}

export interface Warning {
  id: number;
  equipmentId?: string;
  equipmentName?: string;
  source?: string;
  ruleCode?: string;
  parameterName?: string;
  level?: number;
  value?: number | null;
  setpoint?: number | null;
  raisedAt?: string;
  holdUntil?: string | null;
  resetAt?: string | null;
  status?: string;
  ackUser?: string | null;
  ackAt?: string | null;
  mlModelVersion?: string | null;
  // AlertMessage compatibility
  alertId?: number;
  ts?: string;
}

export interface Report {
  id: number;
  number?: string;
  periodFrom?: string;
  periodTo?: string;
  status?: string;
  createdAt?: string;
  createdBy?: string;
  approvedBy?: string | null;
  approvedAt?: string | null;
  equipment?: unknown;
  [k: string]: unknown;
}

export interface WorkOrder {
  id: number;
  reportId?: number | null;
  equipmentCode?: string;
  kind?: string;
  equipmentTestTypeId?: number | null;
  text?: string;
  dueDate?: string;
  status?: string;
  createdAt?: string;
  createdBy?: string;
  [k: string]: unknown;
}

export interface Equipment {
  id?: number;
  code: string;
  name?: string;
  location?: string;
  typeCode?: string;
  status?: string;
  commissionedAt?: string;
  [k: string]: unknown;
}

export interface PassportValue {
  parameterCode: string;
  name?: string;
  parameterName?: string;
  unit?: string | null;
  valueNum?: number | null;
  valueText?: string | null;
  validFrom?: string | null;
  source?: string | null;
}

export interface Parameter {
  id?: number;
  code: string;
  name?: string;
  unit?: string | null;
  kind?: string;
  dataType?: string;
  [k: string]: unknown;
}

export interface ValidityRule {
  id: number;
  equipmentTypeCode?: string;
  typeCode?: string;
  parameterCode?: string;
  parameterName?: string;
  minValue?: number | null;
  maxValue?: number | null;
  maxRatePerMin?: number | null;
  stuckHours?: number | null;
  regulation?: string | null;
  clause?: string | null;
  [k: string]: unknown;
}

export interface WarningRule {
  id: number;
  parameterCode?: string;
  parameterName?: string;
  typeCode?: string;
  level?: number;
  comparison?: string;
  threshold?: number | null;
  holdHours?: number | null;
  resetHours?: number | null;
  regulation?: string | null;
  clause?: string | null;
  [k: string]: unknown;
}

export interface User {
  id: number;
  login: string;
  fullName?: string;
  role?: string;
  roleCode?: string;
  roleName?: string;
  isActive?: boolean;
  active?: boolean;
  createdAt?: string;
}

export interface Role {
  id?: number;
  code: string;
  name?: string;
}

export interface AuditEntry {
  id: number;
  ts?: string;
  userLogin?: string;
  userFullName?: string;
  action?: string;
  objectType?: string;
  objectId?: string | number;
  details?: unknown;
}

export interface Backup {
  name: string;
  size?: number;
  sizeBytes?: number;
  createdAt?: string;
  [k: string]: unknown;
}

// ---------- helpers ----------
function toMillis(t: unknown): number {
  if (typeof t === 'number') return t < 1e12 ? t * 1000 : t;
  return Date.parse(String(t));
}

/** Normalise series: object of arrays of [ts, v] or {ts, value}; or an array of rows {ts, A, B...}. */
export function normalizeHistory(data: unknown): ThermalHistory {
  const out: ThermalHistory = { series: {} };
  if (!data || typeof data !== 'object') return out;
  const d = data as Record<string, unknown>;
  out.from = d.from as string | undefined;
  if (typeof d.bucketSeconds === 'number') out.bucketSeconds = d.bucketSeconds;
  out.to = d.to as string | undefined;
  const raw = (d.series ?? d.points ?? d) as unknown;
  // diagnostics-service returns camelCase point fields; charts use parameter codes
  const KEY: Record<string, string> = {
    thetaH: 'THETA_H', thetaOCalc: 'THETA_O_CALC', topOil: 'TOP_OIL', ambient: 'AMBIENT', iHv: 'I_HV',
    V: 'V', L: 'L', remainingLifeH: 'REMAINING_LIFE', remainingLifePct: 'REMAINING_LIFE_PCT',
  };
  const pushPoint = (rawKey: string, ts: unknown, v: unknown) => {
    const key = KEY[rawKey] ?? rawKey;
    const t = toMillis(ts);
    if (Number.isNaN(t)) return;
    (out.series[key] ||= []).push([t, v == null ? null : Number(v)]);
  };
  if (Array.isArray(raw)) {
    // array of rows {ts, X: v, ...} or {ts, parameterCode, value}
    for (const row of raw as Record<string, unknown>[]) {
      if (!row) continue;
      if ('parameterCode' in row && 'value' in row) pushPoint(String(row.parameterCode), row.ts, row.value);
      else for (const [k, v] of Object.entries(row)) if (k !== 'ts' && typeof v !== 'object') pushPoint(k, row.ts, v);
    }
  } else if (raw && typeof raw === 'object') {
    for (const [key, arr] of Object.entries(raw as Record<string, unknown>)) {
      if (!Array.isArray(arr) || key === 'from' || key === 'to') continue;
      for (const p of arr) {
        if (Array.isArray(p)) pushPoint(key, p[0], p[1]);
        else if (p && typeof p === 'object') {
          const o = p as Record<string, unknown>;
          pushPoint(key, o.ts ?? o.t ?? o.time, o.value ?? o.v);
        }
      }
    }
  }
  for (const k of Object.keys(out.series)) out.series[k].sort((a, b) => a[0] - b[0]);
  return out;
}

const enc = encodeURIComponent;

// ---------- auth / admin ----------
export interface SqlTable {
  name: string;
  description: string;
  columns: { name: string; type: string }[];
}
export interface SqlResult {
  table: string;
  columns: string[];
  rows: (string | null)[][];
  truncated: boolean;
}

export const authApi = {
  sqlCatalog: () => api.get<{ database: string; pgAdminUrl: string; tables: SqlTable[] }>(
    '/admin/sql/tables', undefined, { silent: true }),
  sqlQuery: (sql: string) => api.post<SqlResult>('/admin/sql/query', { sql }, { silent: true }),
  login: (login: string, password: string) =>
    api.post<LoginResponse>('/auth/login', { login, password }, { silent: true }),
  users: async () => asArray<User>(await api.get('/auth/users')),
  createUser: (u: { login: string; fullName: string; roleCode: string; password: string; isActive?: boolean }) =>
    api.post('/auth/users', u),
  updateUser: (id: number, u: { fullName?: string; roleCode?: string; isActive?: boolean; password?: string }) =>
    api.put(`/auth/users/${id}`, u),
  roles: async () => asArray<Role>(await api.get('/auth/roles')),
  audit: async (q: Record<string, string | number | undefined>) => {
    const data = await api.get<unknown>('/audit', q);
    const items = asArray<AuditEntry>(data);
    const total =
      data && typeof data === 'object' && !Array.isArray(data)
        ? Number((data as Record<string, unknown>).totalElements ?? (data as Record<string, unknown>).total ?? items.length)
        : items.length;
    return { items, total, paged: !Array.isArray(data) };
  },
  backups: async () => asArray<Backup>(await api.get('/admin/backups')),
  backup: () => api.post<unknown>('/admin/backup'),
  downloadBackup: (name: string) => downloadFile(`/admin/backups/${enc(name)}/download`, name),
  /** api-gateway: health of every service (ADMIN) */
  system: async () => asArray<ServiceHealth>(await api.get('/admin/system', undefined, { silent: true })),
};

export interface ServiceHealth {
  service: string;
  title?: string;
  status: 'UP' | 'DOWN' | string;
  responseMs?: number | null;
  url?: string;
  error?: string | null;
}

// ---------- collector ----------
export const collectorApi = {
  // collector-service names the equipment code equipmentId and the age ageS
  channels: async () =>
    asArray<Channel & { equipmentId?: string; ageS?: number | null }>(
      await api.get('/collector/channels', undefined, { silent: true }),
    ).map((c) => ({ ...c, equipmentCode: c.equipmentCode ?? c.equipmentId, ageSeconds: c.ageSeconds ?? c.ageS })),
  failures: async (status: 'open' | 'all') =>
    asArray<Failure & { equipmentId?: string | null }>(
      await api.get('/collector/failures', { status }, { silent: true }),
    ).map((f) => ({ ...f, equipmentCode: f.equipmentCode ?? f.equipmentId })),
  /** failures of one unit, optionally in a wall-clock period */
  failuresFor: async (code: string, q: { from?: string; to?: string; limit?: number } = {}) =>
    asArray<Failure & { equipmentId?: string | null }>(
      await api.get('/collector/failures', { status: 'all', equipmentId: code, limit: 1000, ...q }, { silent: true }),
    ).map((f) => ({ ...f, equipmentCode: f.equipmentCode ?? f.equipmentId })),
  confirmFailure: (id: number) => api.post(`/collector/failures/${id}/confirm`),
  sessions: async () => asArray<CommSession>(await api.get('/collector/sessions', undefined, { silent: true })),
  equipment: async () => asArray<Equipment>(await api.get('/collector/equipment')),
  passport: async (code: string) => asArray<PassportValue>(await api.get(`/collector/equipment/${enc(code)}/passport`)),
  setPassport: (code: string, parameterCode: string, value: number | string) =>
    api.put(`/collector/equipment/${enc(code)}/passport/${enc(parameterCode)}`, { value }),
  parameters: async () => asArray<Parameter>(await api.get('/collector/parameters')),
};

// ---------- processing ----------
export interface AsutpEvent {
  id: number;
  equipmentId?: string;
  eventType?: string;
  eventTypeName?: string;
  ts?: string;
  value?: unknown;
  recordPath?: string | null;
}

export const processingApi = {
  events: async (code: string, q: { from?: string; to?: string; limit?: number } = {}) =>
    asArray<AsutpEvent>(await api.get('/processing/events', { equipmentId: code, limit: 1000, ...q }, { silent: true })),
  validityRules: async () => asArray<ValidityRule>(await api.get('/processing/validity-rules')),
  updateValidityRule: (
    id: number,
    r: { minValue?: number | null; maxValue?: number | null; maxRatePerMin?: number | null; stuckHours?: number | null },
  ) => api.put(`/processing/validity-rules/${id}`, r),
};

// ---------- tests ----------
export const testsApi = {
  schedule: async () => asArray<ScheduleItem>(await api.get('/tests/schedule')),
  /** equipment with name, location and status (readable by the laboratory) */
  equipment: async () => asArray<Equipment>(await api.get('/tests/equipment')),
  testTypes: async () => asArray<Record<string, unknown>>(await api.get('/tests/test-types')).map(normTestType),
  instruments: async () =>
    asArray<Instrument & { verificationExpired?: boolean }>(await api.get('/tests/instruments')).map((i) => ({
      ...i,
      expired: i.expired ?? i.verificationExpired,
    })),
  protocols: async (silent = false) => {
    const list = asArray<Record<string, unknown>>(await api.get('/tests/protocols', undefined, { silent }));
    // remarks/results live only in the protocol detail; load it for protocols that are not approved
    return Promise.all(
      list.map(async (row) => {
        if (row.status === 'approved') return normProtocol(row);
        try {
          return normProtocol({ ...row, ...((await api.get(`/tests/protocols/${row.id}`, undefined, { silent: true })) as object) });
        } catch {
          return normProtocol(row);
        }
      }),
    );
  },
  /** protocol list of one unit (no detail requests) */
  protocolsFor: async (code: string) =>
    asArray<Record<string, unknown>>(await api.get('/tests/protocols', { equipmentCode: code }, { silent: true })).map(normProtocol),
  protocol: (id: number) => api.get<Protocol>(`/tests/protocols/${id}`, undefined, { silent: true }),
  create: (b: ProtocolBody) => api.post<Protocol>('/tests/protocols', b),
  revise: (id: number, b: ProtocolBody) => api.post<Protocol>(`/tests/protocols/${id}/revise`, b),
  approve: (id: number) => api.post<Protocol>(`/tests/protocols/${id}/approve`),
  pdf: (id: number) => api.blob(`/tests/protocols/${id}/pdf`),
};

// ---------- diagnostics ----------
export const diagApi = {
  equipment: async () => asArray<EquipmentState>(await api.get('/diagnostics/equipment', undefined, { silent: true })),
  thermalHistory: async (code: string, q: { hours?: number; from?: string; to?: string }) =>
    normalizeHistory(await api.get(`/diagnostics/thermal/${enc(code)}/history`, q, { silent: true })),
  mlHistory: async (code: string, hours = 48) =>
    asArray<MlPoint>(unwrapPoints(await api.get(`/diagnostics/ml/${enc(code)}/history`, { hours }, { silent: true }))),
  warnings: async (status: 'open' | 'all' | 'reset' = 'open') =>
    asArray<Warning>(await api.get('/diagnostics/warnings', { status }, { silent: true })),
  /** complete warning history of one unit (model time) */
  warningsFor: async (code: string, q: { from?: string; to?: string } = {}) =>
    asArray<Warning>(
      await api.get('/diagnostics/warnings', { status: 'all', equipmentId: code, limit: 5000, ...q }, { silent: true }),
    ),
  /** model-time span of the stored data */
  extent: (code: string) =>
    api.get<DataExtent>(`/diagnostics/thermal/${enc(code)}/extent`, undefined, { silent: true }),
  mlHistoryRange: async (code: string, from: string, to: string) =>
    asArray<MlPoint>(unwrapPoints(await api.get(`/diagnostics/ml/${enc(code)}/history`, { from, to }, { silent: true }))),
  ack: (id: number, expectedLevel?: number) =>
    api.post<Warning>(`/diagnostics/warnings/${id}/ack`, {}, { query: { expectedLevel }, silent: true }),
  explain: (code: string, ts?: string) =>
    api.get<Record<string, unknown>>(`/diagnostics/thermal/${enc(code)}/explain`, { ts }),
  rules: async () => asArray<WarningRule>(await api.get('/diagnostics/rules')),
  updateRule: (id: number, r: { threshold?: number | null; holdHours?: number | null; resetHours?: number | null }) =>
    api.put(`/diagnostics/rules/${id}`, r),
};

export interface DataExtent {
  equipmentId: string;
  from?: string | null;
  to?: string | null;
  mlFrom?: string | null;
  mlTo?: string | null;
}

// ---------- ML ----------
export const mlApi = {
  models: (): Promise<unknown> => api.get('/ml/model'),
  train: (tsn?: string, fitMode?: string) =>
    api.post<Record<string, unknown>>('/ml/train', { source: 'synthetic', ...(tsn ? { tsn } : {}), ...(fitMode ? { fitMode } : {}) }),
  job: (jobId: string) => api.get<Record<string, unknown>>(`/ml/train/${enc(jobId)}`, undefined, { silent: true }),
  report: () => api.get<unknown>('/ml/report'),
};

// ---------- reports / work orders ----------
export const reportsApi = {
  // report-service returns createdBy/approvedBy as user objects
  list: async () =>
    asArray<Report>(await api.get('/reports')).map((r) => ({
      ...r,
      createdBy: personName(r.createdBy),
      approvedBy: personName(r.approvedBy) ?? null,
    })),
  get: (id: number) => api.get<Record<string, unknown>>(`/reports/${id}`),
  create: (b: { periodFrom: string; periodTo: string; equipment: string[]; lastModelDay?: boolean }) =>
    api.post<Report>('/reports', b),
  approve: (id: number) => api.post<Report>(`/reports/${id}/approve`),
  download: (id: number, fmt: 'pdf' | 'docx') => downloadFile(`/reports/${id}/${fmt}`, `report-${id}.${fmt}`),
  openPdf: (id: number) => downloadFile(`/reports/${id}/pdf`, `report-${id}.pdf`, true),
  createWorkOrder: (
    reportId: number,
    b: { equipmentCode: string; kind: string; equipmentTestTypeId?: number; text: string; dueDate: string },
  ) => api.post<WorkOrder>(`/reports/${reportId}/work-orders`, b),
  workOrders: async () =>
    asArray<WorkOrder>(await api.get('/work-orders')).map((w) => ({ ...w, createdBy: personName(w.createdBy) })),
  workOrdersFor: async (code: string) =>
    asArray<WorkOrder>(await api.get('/work-orders', { equipmentCode: code }, { silent: true })).map((w) => ({
      ...w,
      createdBy: personName(w.createdBy),
    })),
  setWorkOrderStatus: (id: number, status: string) => api.put(`/work-orders/${id}`, { status }),
};

// ---------- emulator ----------
export const emulatorApi = {
  scenarios: (): Promise<unknown> => api.get('/emulator/scenarios', undefined, { silent: true }),
  start: (name: string, tsn: string) => api.post(`/emulator/scenarios/${enc(name)}/start?tsn=${enc(tsn)}`),
  stop: (name: string, tsn: string) => api.post(`/emulator/scenarios/${enc(name)}/stop?tsn=${enc(tsn)}`),
  state: (): Promise<unknown> => api.get('/emulator/state', undefined, { silent: true }),
};

/** diagnostics-service wraps history rows as {points: [...]} */
function unwrapPoints(data: unknown): unknown {
  return data && typeof data === 'object' && !Array.isArray(data) && Array.isArray((data as { points?: unknown }).points)
    ? (data as { points: unknown[] }).points
    : data;
}

type Rec = Record<string, unknown>;
const personName = (p: unknown): string | undefined =>
  p == null ? undefined : typeof p === 'object' ? String((p as Rec).fullName ?? (p as Rec).login ?? '') : String(p);

/** test-service: results/conditions use parameterCode, regulationCode */
function normTestType(t: Rec): TestType {
  const params = (arr: unknown): TestParam[] =>
    (Array.isArray(arr) ? (arr as Rec[]) : []).map((p) => ({ ...p, code: String(p.code ?? p.parameterCode) }) as TestParam);
  return {
    ...(t as unknown as TestType),
    regulation: (t.regulation ?? t.regulationCode ?? null) as string | null,
    resultParameters: params(t.resultParameters ?? t.results),
    conditionParameters: params(t.conditionParameters ?? t.conditions),
  };
}

/** test-service: validationState pending|ok|remarks; createdBy/approvedBy are user objects */
function normProtocol(p: Rec): Protocol {
  const vs = p.validationState as string | undefined;
  const instrument = p.instrument as Rec | undefined;
  return {
    ...(p as unknown as Protocol),
    validated: (p.validated as boolean | undefined) ?? (vs ? vs !== 'pending' : undefined),
    createdBy: personName(p.createdBy),
    approvedBy: personName(p.approvedBy) ?? null,
    instrumentId: (p.instrumentId as number | undefined) ?? (instrument?.id as number | undefined) ?? null,
  };
}
