// ONE reducer for the engineer workspace (ENG-01): selected equipment, status tab, search, sort keys,
// pagination, layout, global time context, per-key overrides and the pinned cursor.
// Request results are kept outside (hooks); UI drafts (editor, dialogs) live in their components.
import { ColumnKey, normalizePlotOrder, SignalKey } from './registry';
import { dropHiddenSortKeys, SortKey } from './sorting';
import { centredRange, Range } from './format';
import { BuiltinId, builtin, DEFAULT_DURATION, OVERVIEW_LAYOUT, PageSize, ViewLayout, ViewRef } from './views';

export type StatusTab = 'all' | 'active' | 'acknowledged';

/**
 * Global time context. Live = rolling duration ending at the server watermark `modelTo`.
 * Fixed = absolute half-open range (milestone 3: «Период», navigation, zoom); `liveDurationMinutes` is kept so
 * «К текущим данным» can restore the chosen duration.
 */
export type TimeContext =
  | { mode: 'live'; durationMinutes: number }
  | { mode: 'fixed'; range: Range; liveDurationMinutes: number; reason?: 'event' | 'period' | 'navigate' | 'zoom' };

/** Period B of a comparison (milestone 3). */
export type ComparePreset = 'previous' | 'day' | 'week' | 'custom';
export interface CompareSpec { preset: ComparePreset; customFrom?: string }

/** Local time override of one chart, keyed by `${equipmentId}:${signal}` (TIME-03, milestone 3). */
export interface LocalOverride {
  equipmentId: string;
  key: SignalKey;
  time: TimeContext;
  compare: CompareSpec | null;
}
export const overrideKey = (equipmentId: string, key: SignalKey) => `${equipmentId}:${key}`;

/**
 * Pinned cursor (TIME-04): absolute model instant and the frozen display window of its scope
 * (`'global'` = all linked charts, or the override id of one chart with its own period).
 */
export interface CursorPin { ts: string; frozen: Range; scope?: string }
export const GLOBAL = 'global';

/** Zoom history (TIME-02): up to 10 steps per scope; a local entry is the chart's previous override (null = linked). */
export interface ZoomHistory { global: TimeContext[]; local: Record<string, (LocalOverride | null)[]> }
const EMPTY_ZOOM: ZoomHistory = { global: [], local: {} };

export interface MonitorState {
  selected: string | null;
  /** the selected unit disappeared from the accessible snapshot: ask for another selection */
  selectionLost: string | null;
  tab: StatusTab;
  search: string;
  sort: SortKey[];
  page: number;
  pageSize: PageSize;
  layout: { plots: SignalKey[]; columns: ColumnKey[] };
  view: ViewRef;
  time: TimeContext;
  compare: CompareSpec | null;
  overrides: Record<string, LocalOverride>;
  pin: CursorPin | null;
  /** plots revealed temporarily (e.g. «Открыть период события» for a hidden metric); not part of the view */
  revealed: SignalKey[];
  zoom: ZoomHistory;
  /** plot selection before «Оставить только этот» («Вернуть набор» restores it) */
  soloPrev: SignalKey[] | null;
}

export function initialState(start: { ref: ViewRef; layout: ViewLayout } = { ref: 'builtin:overview', layout: OVERVIEW_LAYOUT }): MonitorState {
  return {
    selected: null,
    selectionLost: null,
    tab: 'all',
    search: '',
    sort: start.layout.sort,
    page: 0,
    pageSize: start.layout.pageSize,
    layout: { plots: start.layout.plots, columns: start.layout.columns },
    view: start.ref,
    // a new login always starts live with no search, filter, pin, override or comparison
    time: { mode: 'live', durationMinutes: start.layout.liveDurationMinutes || DEFAULT_DURATION },
    compare: null,
    overrides: {},
    pin: null,
    revealed: [],
    zoom: EMPTY_ZOOM,
    soloPrev: null,
  };
}

export type MonitorAction =
  | { type: 'select'; code: string }
  | { type: 'selectionLost'; code: string }
  | { type: 'setTab'; tab: StatusTab }
  | { type: 'setSearch'; search: string }
  | { type: 'clearFilters' }
  /** «Показать»: clear only the filters that exclude the selected unit and jump to its page */
  | { type: 'reveal'; clearSearch: boolean; clearTab: boolean; page: number }
  | { type: 'setSort'; sort: SortKey[] }
  | { type: 'setPage'; page: number }
  | { type: 'setPageSize'; pageSize: PageSize }
  | { type: 'applyLayout'; plots: SignalKey[]; columns: ColumnKey[] }
  | { type: 'applyView'; ref: ViewRef; layout: ViewLayout; plotsOnly: boolean }
  | { type: 'resetView' }
  | { type: 'setDuration'; minutes: number }
  | { type: 'setFixedRange'; range: Range; reason?: 'event' | 'period' | 'navigate' | 'zoom' }
  | { type: 'openEventPeriod'; center: string; modelTo: string | null; reveal: SignalKey[] }
  | { type: 'returnLive' }
  | { type: 'returnAllLive' }
  /** a fixed B pins a rolling A at `fixA` */
  | { type: 'setCompare'; compare: CompareSpec | null; fixA?: Range }
  | { type: 'zoom'; scope: 'global'; range: Range }
  | { type: 'zoom'; scope: 'local'; equipmentId: string; key: SignalKey; range: Range; compare: CompareSpec | null }
  | { type: 'zoomBack'; scope: string }
  | { type: 'soloPlot'; key: SignalKey }
  | { type: 'restoreSet' }
  | { type: 'setOverride'; override: LocalOverride }
  | { type: 'removeOverride'; id: string }
  | { type: 'clearOverrides' }
  | { type: 'setPin'; pin: CursorPin | null }
  | { type: 'markView'; ref: ViewRef }
  | { type: 'reset'; start?: { ref: ViewRef; layout: ViewLayout } };

/** A pin of a chart with its own period survives changes of the global context. */
const localPin = (p: CursorPin | null) => (p && p.scope && p.scope !== GLOBAL ? p : null);

export const durationOf = (t: TimeContext) => (t.mode === 'live' ? t.durationMinutes : t.liveDurationMinutes);

export function monitorReducer(state: MonitorState, a: MonitorAction): MonitorState {
  switch (a.type) {
    case 'select': {
      if (a.code === state.selected && !state.selectionLost) return state;
      // global range and comparison stay; local overrides, zoom history and the pin are per unit
      return { ...state, selected: a.code, selectionLost: null, overrides: {}, pin: null, zoom: EMPTY_ZOOM };
    }
    case 'selectionLost':
      return state.selected === a.code ? { ...state, selected: null, selectionLost: a.code, overrides: {}, pin: null, zoom: EMPTY_ZOOM } : state;
    case 'setTab':
      return state.tab === a.tab ? state : { ...state, tab: a.tab, page: 0 };
    case 'setSearch':
      return state.search === a.search ? state : { ...state, search: a.search, page: 0 };
    case 'clearFilters':
      return { ...state, search: '', tab: 'all', page: 0 };
    case 'reveal':
      return { ...state, search: a.clearSearch ? '' : state.search, tab: a.clearTab ? 'all' : state.tab, page: a.page };
    case 'setSort':
      return { ...state, sort: a.sort.slice(0, 2), page: 0 };
    case 'setPage':
      return { ...state, page: Math.max(0, a.page) };
    case 'setPageSize':
      return { ...state, pageSize: a.pageSize, page: 0 };
    case 'applyLayout': {
      const plots = normalizePlotOrder(a.plots);
      if (!plots.length) return state; // 1–18 plots required
      const { keys } = dropHiddenSortKeys(state.sort, a.columns);
      const sortChanged = keys.length !== state.sort.length;
      // hiding an overridden chart removes its override on Apply
      const overrides = Object.fromEntries(Object.entries(state.overrides).filter(([, o]) => plots.includes(o.key)));
      return {
        ...state, layout: { plots, columns: [...a.columns] }, sort: keys, page: sortChanged ? 0 : state.page, overrides,
        revealed: state.revealed.filter((k) => !plots.includes(k)), soloPrev: null,
        pin: state.pin && state.pin.scope && state.pin.scope !== GLOBAL && !overrides[state.pin.scope] ? null : state.pin,
      };
    }
    case 'applyView': {
      const plots = normalizePlotOrder(a.layout.plots);
      if (a.plotsOnly) {
        return { ...state, view: a.ref, layout: { ...state.layout, plots }, revealed: [], soloPrev: null };
      }
      // applying a saved layout while investigating history preserves the current time context
      const time: TimeContext = state.time.mode === 'live'
        ? { mode: 'live', durationMinutes: a.layout.liveDurationMinutes }
        : { ...state.time, liveDurationMinutes: a.layout.liveDurationMinutes };
      return {
        ...state, view: a.ref, layout: { plots, columns: [...a.layout.columns] }, sort: a.layout.sort,
        pageSize: a.layout.pageSize, page: 0, time, revealed: [], soloPrev: null,
      };
    }
    case 'resetView': {
      const o = builtin('overview' as BuiltinId).layout;
      // returns to «Обзор», clears filters and exceptions, keeps the selected equipment
      return {
        ...initialState({ ref: 'builtin:overview', layout: o }),
        selected: state.selected, selectionLost: state.selectionLost,
      };
    }
    case 'setDuration':
      return { ...state, time: { mode: 'live', durationMinutes: a.minutes }, pin: localPin(state.pin) };
    case 'setFixedRange':
      return { ...state, time: { mode: 'fixed', range: a.range, liveDurationMinutes: durationOf(state.time), reason: a.reason }, pin: localPin(state.pin) };
    case 'openEventPeriod': {
      const d = durationOf(state.time);
      return {
        ...state,
        time: { mode: 'fixed', range: centredRange(a.center, d, a.modelTo), liveDurationMinutes: d, reason: 'event' },
        pin: localPin(state.pin),
        revealed: a.reveal.filter((k) => !state.layout.plots.includes(k)),
      };
    }
    case 'returnLive':
      // restores the global rolling window and clears the global comparison and pin; overrides stay
      return { ...state, time: { mode: 'live', durationMinutes: durationOf(state.time) }, compare: null, pin: localPin(state.pin), revealed: [] };
    case 'returnAllLive':
      return {
        ...state, time: { mode: 'live', durationMinutes: durationOf(state.time) }, compare: null, pin: null, overrides: {}, revealed: [],
        zoom: EMPTY_ZOOM,
      };
    case 'setCompare': {
      const time: TimeContext = a.compare && a.fixA && state.time.mode === 'live'
        ? { mode: 'fixed', range: a.fixA, liveDurationMinutes: state.time.durationMinutes, reason: 'period' } : state.time;
      return { ...state, compare: a.compare, time };
    }
    case 'setOverride':
      return { ...state, overrides: { ...state.overrides, [overrideKey(a.override.equipmentId, a.override.key)]: a.override } };
    case 'removeOverride': {
      const { [a.id]: _drop, ...rest } = state.overrides;
      void _drop;
      const { [a.id]: _z, ...zoomLocal } = state.zoom.local;
      void _z;
      return { ...state, overrides: rest, zoom: { ...state.zoom, local: zoomLocal }, pin: state.pin?.scope === a.id ? null : state.pin };
    }
    case 'clearOverrides':
      // «Синхронизировать все»: drop every override and local comparison and use the global context
      return {
        ...state, overrides: {}, zoom: { ...state.zoom, local: {} },
        pin: state.pin && state.pin.scope && state.pin.scope !== GLOBAL ? null : state.pin,
      };
    case 'zoom': {
      if (a.scope === 'global') {
        const prev = [...state.zoom.global, state.time].slice(-MAX_ZOOM);
        return {
          ...state, zoom: { ...state.zoom, global: prev }, pin: localPin(state.pin),
          time: { mode: 'fixed', range: a.range, liveDurationMinutes: durationOf(state.time), reason: 'zoom' },
        };
      }
      const id = overrideKey(a.equipmentId, a.key);
      const before = state.overrides[id] ?? null;
      const stack = [...(state.zoom.local[id] ?? []), before].slice(-MAX_ZOOM);
      const base = before?.time ?? state.time;
      const override: LocalOverride = {
        equipmentId: a.equipmentId, key: a.key, compare: before ? before.compare : a.compare,
        time: { mode: 'fixed', range: a.range, liveDurationMinutes: durationOf(base), reason: 'zoom' },
      };
      return {
        ...state, overrides: { ...state.overrides, [id]: override }, zoom: { ...state.zoom, local: { ...state.zoom.local, [id]: stack } },
        pin: state.pin?.scope === id ? null : state.pin,
      };
    }
    case 'zoomBack': {
      if (a.scope === GLOBAL) {
        const stack = state.zoom.global;
        if (!stack.length) return state;
        return { ...state, time: stack[stack.length - 1], zoom: { ...state.zoom, global: stack.slice(0, -1) }, pin: null };
      }
      const stack = state.zoom.local[a.scope] ?? [];
      if (!stack.length) return state;
      const prev = stack[stack.length - 1];
      const local = { ...state.zoom.local, [a.scope]: stack.slice(0, -1) };
      const { [a.scope]: _cur, ...rest } = state.overrides;
      void _cur;
      return {
        ...state, overrides: prev ? { ...rest, [a.scope]: prev } : rest, zoom: { ...state.zoom, local },
        pin: state.pin?.scope === a.scope ? null : state.pin,
      };
    }
    case 'soloPlot':
      // «Оставить только этот»: the overview shows just this plot; «Вернуть набор» restores selection and order
      return { ...state, soloPrev: state.soloPrev ?? state.layout.plots, layout: { ...state.layout, plots: [a.key] }, revealed: [] };
    case 'restoreSet':
      return state.soloPrev ? { ...state, layout: { ...state.layout, plots: state.soloPrev }, soloPrev: null } : state;
    case 'setPin':
      return { ...state, pin: a.pin };
    case 'markView':
      return { ...state, view: a.ref };
    case 'reset':
      return initialState(a.start);
    default:
      return state;
  }
}

/** Layout part of the state in the persisted view shape. */
export function currentLayout(s: MonitorState): ViewLayout {
  return {
    plots: s.layout.plots, columns: s.layout.columns, sort: s.sort, pageSize: s.pageSize,
    liveDurationMinutes: durationOf(s.time),
  };
}

/** Resolved global window for the overview. Live windows need the watermark. */
export function resolveWindow(time: TimeContext, modelTo: string | null): Range | null {
  if (time.mode === 'fixed') return time.range;
  if (!modelTo) return null;
  const to = Date.parse(modelTo);
  if (!Number.isFinite(to)) return null;
  const from = to - time.durationMinutes * 60_000;
  return { from: new Date(from).toISOString().replace('.000Z', 'Z'), to: new Date(to).toISOString().replace('.000Z', 'Z') };
}

/** Plots shown in the overview: the view's plots plus temporarily revealed ones, in group order. */
export function visiblePlots(s: MonitorState): SignalKey[] {
  return normalizePlotOrder([...s.layout.plots, ...s.revealed]);
}

export const isHistorical = (s: MonitorState) => s.time.mode === 'fixed' || !!s.pin;

const MAX_ZOOM = 10;

/** Override id of a chart when it has its own period, else `'global'`. */
export function scopeOf(s: MonitorState, key: SignalKey): string {
  if (!s.selected) return GLOBAL;
  const id = overrideKey(s.selected, key);
  return s.overrides[id] ? id : GLOBAL;
}
export const overrideOf = (s: MonitorState, key: SignalKey): LocalOverride | null =>
  (s.selected ? s.overrides[overrideKey(s.selected, key)] ?? null : null);
export const effectiveTime = (s: MonitorState, key: SignalKey): TimeContext => overrideOf(s, key)?.time ?? s.time;
export const effectiveCompare = (s: MonitorState, key: SignalKey): CompareSpec | null => {
  const o = overrideOf(s, key);
  return o ? o.compare : s.compare;
};
export const pinOf = (s: MonitorState, scope: string): CursorPin | null => (s.pin && (s.pin.scope ?? GLOBAL) === scope ? s.pin : null);

/** Window of the linked charts: frozen while the cursor is pinned there. */
export function globalWindow(s: MonitorState, modelTo: string | null): Range | null {
  return pinOf(s, GLOBAL)?.frozen ?? resolveWindow(s.time, modelTo);
}

/** Window of one chart: its own period when overridden (frozen while pinned), else the linked window. */
export function plotWindow(s: MonitorState, key: SignalKey, modelTo: string | null): Range | null {
  const scope = scopeOf(s, key);
  if (scope === GLOBAL) return globalWindow(s, modelTo);
  return pinOf(s, scope)?.frozen ?? resolveWindow(s.overrides[scope].time, modelTo);
}

/** Visible plots that use their own period on the selected unit. */
export function overriddenPlots(s: MonitorState): SignalKey[] {
  return visiblePlots(s).filter((k) => scopeOf(s, k) !== GLOBAL);
}

export const zoomDepth = (s: MonitorState, scope: string) => (scope === GLOBAL ? s.zoom.global.length : s.zoom.local[scope]?.length ?? 0);
