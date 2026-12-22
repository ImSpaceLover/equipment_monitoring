// Built-in and personal views (SEL-03). Only the layout is stored, in browser storage keyed by deployment and
// stable authenticated user ID. Never readings, alerts, credentials, search terms or absolute periods.
import { ALL_PLOTS, ColumnKey, DEFAULT_COLUMNS, isColumnKey, isSignalKey, normalizePlotOrder, SignalKey } from './registry';
import { sanitizeSort, SortKey } from './sorting';

export const SCHEMA_VERSION = 1;
export const PAGE_SIZES = [6, 12, 24, 48] as const;
export type PageSize = (typeof PAGE_SIZES)[number];
export const LIVE_DURATIONS = [360, 720, 1440, 2880, 10080] as const;
export const DEFAULT_DURATION = 1440;
export const MAX_VIEWS = 20;
export const MAX_NAME = 48;

/** The persisted shape, exactly as in the specification. */
export interface ViewLayout {
  plots: SignalKey[];
  columns: ColumnKey[];
  sort: SortKey[];
  pageSize: PageSize;
  liveDurationMinutes: number;
}
export interface StoredView extends ViewLayout { schemaVersion: 1; name: string }
export interface PersonalView extends StoredView { id: string }

export type BuiltinId = 'overview' | 'ml' | 'resource' | 'all18';
export interface BuiltinView {
  id: BuiltinId;
  name: string;
  /** presets other than «Обзор» change plots only */
  plotsOnly: boolean;
  layout: ViewLayout;
}

export const OVERVIEW_LAYOUT: ViewLayout = {
  plots: [...ALL_PLOTS],
  columns: [...DEFAULT_COLUMNS],
  sort: [{ key: 'equipment', direction: 'asc' }],
  pageSize: 6,
  liveDurationMinutes: DEFAULT_DURATION,
};

export const BUILTIN_VIEWS: BuiltinView[] = [
  { id: 'overview', name: 'Обзор', plotsOnly: false, layout: OVERVIEW_LAYOUT },
  {
    id: 'ml', name: 'Анализ ML', plotsOnly: true,
    layout: { ...OVERVIEW_LAYOUT, plots: ['TOP_OIL', 'THETA_H', 'ML_PREDICTED', 'E', 'ML_RESIDUAL_LEVEL', 'ML_EXCEED_HOURS'] },
  },
  {
    id: 'resource', name: 'Ресурс', plotsOnly: true,
    layout: { ...OVERVIEW_LAYOUT, plots: ['THETA_H', 'K', 'V', 'L', 'REMAINING_LIFE', 'REMAINING_LIFE_PCT'] },
  },
  { id: 'all18', name: 'Все 18', plotsOnly: true, layout: { ...OVERVIEW_LAYOUT, plots: [...ALL_PLOTS] } },
];
export const builtin = (id: BuiltinId) => BUILTIN_VIEWS.find((v) => v.id === id)!;

/** Reference to the applied view: «builtin:ml» or «user:<id>». */
export type ViewRef = `builtin:${BuiltinId}` | `user:${string}`;

const sameList = <T,>(a: readonly T[], b: readonly T[]) => a.length === b.length && a.every((x, i) => x === b[i]);
const sameSort = (a: SortKey[], b: SortKey[]) => a.length === b.length && a.every((k, i) => k.key === b[i].key && k.direction === b[i].direction);

/** «Изменён»: the current layout differs from what the view defines (plots only for focused presets). */
export function isModified(current: ViewLayout, view: { plotsOnly?: boolean; layout: ViewLayout }): boolean {
  if (!sameList(current.plots, view.layout.plots)) return true;
  if (view.plotsOnly) return false;
  return !sameList(current.columns, view.layout.columns) || !sameSort(current.sort, view.layout.sort)
    || current.pageSize !== view.layout.pageSize || current.liveDurationMinutes !== view.layout.liveDurationMinutes;
}

// ---------- validation ----------

export function validateName(raw: string, existing: { id?: string; name: string }[], selfId?: string): string | null {
  const name = raw.trim();
  if (!name) return 'Введите название';
  if (name.length > MAX_NAME) return `Не более ${MAX_NAME} символов`;
  const lower = name.toLocaleLowerCase('ru');
  if (BUILTIN_VIEWS.some((b) => b.name.toLocaleLowerCase('ru') === lower)) return 'Так называется встроенный вид';
  if (existing.some((v) => v.id !== selfId && v.name.trim().toLocaleLowerCase('ru') === lower)) return 'Вид с таким названием уже есть';
  return null;
}

/** Skip removed metric IDs, remove duplicates, validate sort keys and fall back to defaults if unusable. */
export function sanitizeLayout(raw: unknown): ViewLayout {
  const o = (raw && typeof raw === 'object' ? raw : {}) as Record<string, unknown>;
  const plotsIn = Array.isArray(o.plots) ? o.plots.filter(isSignalKey) : [];
  const plots = normalizePlotOrder(plotsIn);
  const columnsIn = Array.isArray(o.columns) ? o.columns.filter(isColumnKey) : null;
  const columns = columnsIn ? columnsIn.filter((k, i) => columnsIn.indexOf(k) === i).slice(0, 19) : [...DEFAULT_COLUMNS];
  const pageSize = (PAGE_SIZES as readonly number[]).includes(Number(o.pageSize)) ? (Number(o.pageSize) as PageSize) : 6;
  const dur = Number(o.liveDurationMinutes);
  return {
    plots: plots.length ? plots : [...ALL_PLOTS],
    columns,
    sort: sanitizeSort(o.sort, columns),
    pageSize,
    liveDurationMinutes: (LIVE_DURATIONS as readonly number[]).includes(dur) ? dur : DEFAULT_DURATION,
  };
}

export function toStoredView(name: string, layout: ViewLayout): StoredView {
  return {
    schemaVersion: SCHEMA_VERSION,
    name: name.trim(),
    plots: [...layout.plots],
    columns: [...layout.columns],
    sort: layout.sort.map((k) => ({ ...k })),
    pageSize: layout.pageSize,
    liveDurationMinutes: layout.liveDurationMinutes,
  };
}

// ---------- persistence ----------

export interface ViewStore {
  schemaVersion: 1;
  views: PersonalView[];
  /** explicitly chosen startup view («Использовать при входе») */
  startupViewId: string | null;
  /** last applied layout and its view, used at login when no startup view is chosen */
  last: { ref: ViewRef; layout: ViewLayout } | null;
}

export const emptyStore = (): ViewStore => ({ schemaVersion: SCHEMA_VERSION, views: [], startupViewId: null, last: null });

export function storageKey(deployment: string, userId: string): string {
  return `cobalt.monitor.views|${deployment}|${userId}`;
}

/** Parse and validate a stored document; unusable parts fall back to defaults. */
export function parseStore(text: string | null): ViewStore {
  if (!text) return emptyStore();
  let raw: unknown;
  try {
    raw = JSON.parse(text);
  } catch {
    return emptyStore();
  }
  if (!raw || typeof raw !== 'object' || (raw as { schemaVersion?: unknown }).schemaVersion !== SCHEMA_VERSION) return emptyStore();
  const o = raw as Record<string, unknown>;
  const views: PersonalView[] = [];
  for (const v of Array.isArray(o.views) ? o.views : []) {
    if (!v || typeof v !== 'object') continue;
    const r = v as Record<string, unknown>;
    if (typeof r.id !== 'string' || typeof r.name !== 'string') continue;
    if (validateName(r.name, views) !== null) continue;
    if (views.length >= MAX_VIEWS) break;
    views.push({ id: r.id, ...toStoredView(r.name, sanitizeLayout(r)) });
  }
  const startup = typeof o.startupViewId === 'string' && views.some((v) => v.id === o.startupViewId) ? o.startupViewId : null;
  let last: ViewStore['last'] = null;
  const l = o.last as { ref?: unknown; layout?: unknown } | null | undefined;
  if (l && typeof l.ref === 'string' && /^(builtin:(overview|ml|resource|all18)|user:.+)$/.test(l.ref)) {
    last = { ref: l.ref as ViewRef, layout: sanitizeLayout(l.layout) };
  }
  return { schemaVersion: SCHEMA_VERSION, views, startupViewId: startup, last };
}

export interface StorageLike {
  getItem(k: string): string | null;
  setItem(k: string, v: string): void;
}

/** Storage wrapper that reports availability instead of throwing. */
export class ViewPersistence {
  readonly key: string;
  private storage: StorageLike | null;
  available: boolean;

  constructor(deployment: string, userId: string, storage?: StorageLike | null) {
    this.key = storageKey(deployment, userId);
    this.storage = storage === undefined ? safeLocalStorage() : storage;
    this.available = !!this.storage;
  }

  load(): ViewStore {
    if (!this.storage) return emptyStore();
    try {
      return parseStore(this.storage.getItem(this.key));
    } catch {
      this.available = false;
      return emptyStore();
    }
  }

  save(store: ViewStore): boolean {
    if (!this.storage) return false;
    try {
      this.storage.setItem(this.key, JSON.stringify(store));
      this.available = true;
      return true;
    } catch {
      this.available = false;
      return false;
    }
  }
}

function safeLocalStorage(): StorageLike | null {
  try {
    const s = window.localStorage;
    const probe = '__cobalt_probe__';
    s.setItem(probe, '1');
    s.removeItem(probe);
    return s;
  } catch {
    return null;
  }
}

/** Layout and view a new login starts with: startup view, else last applied layout, else «Обзор». */
export function startupLayout(store: ViewStore): { ref: ViewRef; layout: ViewLayout } {
  const startup = store.views.find((v) => v.id === store.startupViewId);
  if (startup) return { ref: `user:${startup.id}`, layout: sanitizeLayout(startup) };
  if (store.last) {
    const ref = store.last.ref.startsWith('user:') && !store.views.some((v) => `user:${v.id}` === store.last!.ref)
      ? 'builtin:overview' : store.last.ref;
    return { ref, layout: store.last.layout };
  }
  return { ref: 'builtin:overview', layout: OVERVIEW_LAYOUT };
}

export function newViewId(): string {
  return Math.random().toString(36).slice(2, 10) + Date.now().toString(36);
}

export function viewName(ref: ViewRef, store: ViewStore): string {
  if (ref.startsWith('builtin:')) return builtin(ref.slice(8) as BuiltinId).name;
  return store.views.find((v) => `user:${v.id}` === ref)?.name ?? 'Обзор';
}

/** Definition the «Изменён» badge compares against. */
export function viewDefinition(ref: ViewRef, store: ViewStore): { plotsOnly: boolean; layout: ViewLayout } {
  if (ref.startsWith('builtin:')) {
    const b = builtin(ref.slice(8) as BuiltinId);
    return { plotsOnly: b.plotsOnly, layout: b.layout };
  }
  const v = store.views.find((x) => `user:${x.id}` === ref);
  return v ? { plotsOnly: false, layout: sanitizeLayout(v) } : { plotsOnly: false, layout: OVERVIEW_LAYOUT };
}
