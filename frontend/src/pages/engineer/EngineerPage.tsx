// «Мониторинг ТСН» (Cobalt) — coordinator of the engineer workspace. Fleet table on top, the selected unit's
// current warnings and trends below. State lives in ONE reducer (monitor/state.ts); request results in hooks.
// The previous screen stays at /engineer/classic (feature flag VITE_ENGINEER_UI=classic restores it at /engineer).
import { useCallback, useEffect, useMemo, useReducer, useRef, useState } from 'react';
import { App, ConfigProvider, Select } from 'antd';
import { useAuth } from '../../auth';
import { useStompStatus, useTopic } from '../../hooks/useTopic';
import { mergeWarning } from '../../hooks/useWarnings';
import { eqLabel } from '../../utils/labels';
import { AnnouncerProvider, useAnnounce } from './monitor/components/Announcer';
import FleetTable from './monitor/components/FleetTable';
import FleetToolbar, { sortFieldsOf } from './monitor/components/FleetToolbar';
import MonitorHeader, { TRANSPORT_FAILED, ViewActions } from './monitor/components/MonitorHeader';
import { connectionState } from './monitor/connection';
import ParameterDrawer, { Draft, EditorTab } from './monitor/components/ParameterDrawer';
import ExpandedPlot from './monitor/components/ExpandedPlot';
import ExplainModal from './ExplainModal';
import TrendOverview from './monitor/components/TrendOverview';
import WarningStrip from './monitor/components/WarningStrip';
import { useOpenLayers } from './monitor/components/layers';
import { deriveFleet, locateSelection, paginate } from './monitor/fleet';
import { useEquipmentContext, useReconcile, useSeries, useSnapshot, useStableOrder } from './monitor/hooks';
import { applyLive, LiveMessage } from './monitor/live';
import { isSignalKey, SignalKey, SIGNALS } from './monitor/registry';
import { overviewPlan } from './monitor/series';
import { clickSort, describeSort, SortField, SortKey } from './monitor/sorting';
import {
  currentLayout, effectiveCompare, GLOBAL, globalWindow, initialState, isHistorical, LocalOverride, monitorReducer, overrideOf, pinOf,
  plotWindow, StatusTab, visiblePlots, zoomDepth,
} from './monitor/state';
import { boundsOf, compareRange } from './monitor/time';
import { mskStamp } from './monitor/format';
import { useTimeActions } from './monitor/useTimeActions';
import type { MonitorWarning } from './monitor/types';
import { useAck } from './monitor/useAck';
import {
  builtin, BuiltinId, isModified, newViewId, PAGE_SIZES, PageSize, sanitizeLayout, startupLayout, toStoredView,
  viewDefinition, viewName, ViewPersistence, ViewStore,
} from './monitor/views';
import './monitor/cobalt.css';

const COBALT_THEME = {
  token: {
    colorPrimary: '#215bcd', colorText: '#162a48', colorTextSecondary: '#566882', colorTextDescription: '#566882',
    colorBorder: '#c9d4e5', colorBorderSecondary: '#dae2ef', colorBgLayout: '#fcfcff', borderRadius: 6, controlHeight: 40,
    fontFamily: "'IBM Plex Sans', system-ui, -apple-system, 'Segoe UI', Roboto, Arial, sans-serif", fontSize: 15,
  },
};

export default function EngineerPage() {
  const { user } = useAuth();
  // a different user gets a fresh workspace; in-memory state is dropped on logout (the page unmounts)
  const userId = String(user?.id ?? user?.login ?? 'anonymous');
  return (
    <ConfigProvider theme={COBALT_THEME}>
      <AnnouncerProvider>
        <Workspace key={userId} userId={userId} />
      </AnnouncerProvider>
    </ConfigProvider>
  );
}

function useViews(userId: string) {
  const persistence = useMemo(() => new ViewPersistence(location.host, userId), [userId]);
  const [store, setStore] = useState<ViewStore>(() => persistence.load());
  const [available, setAvailable] = useState(persistence.available);
  const save = useCallback((next: ViewStore) => {
    setStore(next);
    persistence.save(next);
    setAvailable(persistence.available);
  }, [persistence]);
  return { store, save, available };
}

function Workspace({ userId }: { userId: string }) {
  const { message } = App.useApp();
  const announce = useAnnounce();
  const views = useViews(userId);
  const [state, dispatch] = useReducer(monitorReducer, undefined, () => initialState(startupLayout(views.store)));
  const [drawer, setDrawer] = useState<{ open: boolean; tab: EditorTab }>({ open: false, tab: 'plots' });
  const [sortOpen, setSortOpen] = useState(false);
  const [plot, setPlot] = useState<SignalKey | null>(null);
  const [explain, setExplain] = useState<{ code: string; ts: string } | null>(null);
  const [hold, setHold] = useState({ focus: false, hover: false });
  const openLayers = useOpenLayers();
  const stomp = useStompStatus();

  // ---------- data ----------
  const snapshot = useSnapshot(state.layout.columns);
  const snap = snapshot.data;
  const rows = useMemo(() => snap?.rows ?? [], [snap]);
  const modelTo = snap?.modelTo ?? null;
  const warningsAvailable = !!snap?.warningsAvailable;
  const context = useEquipmentContext(state.selected);
  const bounds = useMemo(() => boundsOf(context.data, modelTo), [context.data, modelTo]);
  // linked charts share one window (frozen while the cursor is pinned); charts with their own period have theirs
  const range = globalWindow(state, modelTo);
  const globalB = range && state.compare ? compareRange(range, state.compare) : null;
  const plots = visiblePlots(state);
  const local: Partial<Record<SignalKey, { range: ReturnType<typeof plotWindow>; compare: ReturnType<typeof compareRange> }>> = {};
  const overrides: Partial<Record<SignalKey, LocalOverride>> = {};
  for (const k of plots) {
    const o = overrideOf(state, k);
    if (!o) continue;
    overrides[k] = o;
    const r = plotWindow(state, k, modelTo);
    const spec = effectiveCompare(state, k);
    local[k] = { range: r, compare: r && spec ? compareRange(r, spec) : null };
  }
  const planKey = JSON.stringify([plots, range, globalB, local]);
  // eslint-disable-next-line react-hooks/exhaustive-deps
  const plan = useMemo(() => overviewPlan(plots, { range, compare: globalB }, local), [planKey]);
  const anyLive = (state.time.mode === 'live' && !pinOf(state, GLOBAL))
    || Object.entries(overrides).some(([, o]) => o!.time.mode === 'live' && !state.pin);
  const series = useSeries(state.selected, plan.windows, { live: anyLive, userId });
  // reconnect: snapshot, selected context and live trends are refreshed together before the screen is marked current
  const reconciling = useReconcile(() => [snapshot.refresh(), context.refresh(), anyLive ? series.refetch() : Promise.resolve()]);

  // ---------- fleet ----------
  const fleet = useMemo(() => deriveFleet(rows, { tab: state.tab, search: state.search, sort: state.sort, warningsAvailable }),
    [rows, state.tab, state.search, state.sort, warningsAvailable]);
  const userKey = JSON.stringify([state.tab, state.search, state.sort, state.pageSize, state.layout.columns]);
  const ack = useAck({
    mergeWarning: useCallback((w: MonitorWarning) => context.setData((c) => (c ? { ...c, warnings: mergeWarning(c.warnings, w) } : c)), [context.setData]),
    reconcile: useCallback(() => Promise.all([context.refresh(), snapshot.refresh()]), [context.refresh, snapshot.refresh]),
    announce,
  });
  const ackPending = Object.values(ack.machine.entries).some((e) => e.phase === 'pending' || e.phase === 'reconciling');
  const holding = hold.focus || hold.hover || openLayers > 0 || drawer.open || ackPending;
  const allCodes = useMemo(() => rows.map((r) => r.equipmentId), [rows]);
  const stable = useStableOrder(fleet.order, allCodes, userKey, holding);
  const slice = paginate(stable.order, state.page, state.pageSize);
  const byCode = useMemo(() => new Map(rows.map((r) => [r.equipmentId, r])), [rows]);
  const pageRows = slice.codes.map((c) => byCode.get(c)!).filter(Boolean);

  useEffect(() => {
    if (slice.page !== state.page) dispatch({ type: 'setPage', page: slice.page });
  }, [slice.page, state.page]);

  // first load: the first unit in the initial order; a removed unit is never silently replaced
  useEffect(() => {
    if (!snap) return;
    if (!state.selected && !state.selectionLost && fleet.order.length) dispatch({ type: 'select', code: fleet.order[0] });
    else if (state.selected && !byCode.has(state.selected)) {
      dispatch({ type: 'selectionLost', code: state.selected });
      announce(`${eqLabel(state.selected)} больше недоступен. Выберите другой ТСН`);
    }
  }, [snap, state.selected, state.selectionLost, fleet.order, byCode, announce]);

  // ---------- live ----------
  useTopic<LiveMessage>(state.selected ? `/topic/telemetry/${state.selected}` : null, (m) => {
    const code = state.selected;
    if (!code) return;
    snapshot.setData((s) => (s ? applyLive(s, code, m) : s));
    series.invalidate();
  });
  const warnTimer = useRef<ReturnType<typeof setTimeout>>();
  useTopic<MonitorWarning>('/topic/warnings', (w) => {
    // warning changes are never deferred: counts are re-read at once, the selected unit's strip too
    if (w && w.status === 'active' && w.id != null) announce(`Предупреждение ${eqLabel(w.equipmentId)}, уровень ${w.level ?? '—'}`);
    if (w?.equipmentId && w.equipmentId === state.selected) {
      context.setData((c) => (c ? { ...c, warnings: mergeWarning(c.warnings, w) } : c));
    }
    clearTimeout(warnTimer.current);
    warnTimer.current = setTimeout(() => {
      void snapshot.refresh();
      void context.refresh();
    }, 150);
  });
  useTopic('/topic/health', () => {
    clearTimeout(warnTimer.current);
    warnTimer.current = setTimeout(() => void snapshot.refresh(), 500);
  });
  useEffect(() => () => clearTimeout(warnTimer.current), []);

  // ---------- views ----------
  const layout = currentLayout(state);
  const def = viewDefinition(state.view, views.store);
  const modified = isModified(layout, def);
  const lastSaved = useRef('');
  useEffect(() => {
    // remember the last applied layout (used at the next login unless a startup view is chosen)
    const key = JSON.stringify([state.view, layout]);
    if (key === lastSaved.current) return;
    lastSaved.current = key;
    views.save({ ...views.store, last: { ref: state.view, layout } });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [state.view, JSON.stringify(layout)]);

  const viewActions: ViewActions = {
    applyBuiltin: (id: BuiltinId) => {
      const b = builtin(id);
      dispatch({ type: 'applyView', ref: `builtin:${id}`, layout: b.layout, plotsOnly: b.plotsOnly });
      announce(`Вид «${b.name}»`);
    },
    applyPersonal: (id) => {
      const v = views.store.views.find((x) => x.id === id);
      if (!v) return;
      dispatch({ type: 'applyView', ref: `user:${id}`, layout: sanitizeLayout(v), plotsOnly: false });
      announce(`Вид «${v.name}»`);
    },
    saveAs: (name, startup) => {
      const id = newViewId();
      const next = { ...views.store, views: [...views.store.views, { id, ...toStoredView(name, layout) }], startupViewId: startup ? id : views.store.startupViewId };
      views.save(next);
      dispatch({ type: 'markView', ref: `user:${id}` });
      message.success(views.available ? `Вид «${name.trim()}» сохранён в этом браузере` : 'Настройки действуют до закрытия страницы');
    },
    update: (id) => {
      views.save({ ...views.store, views: views.store.views.map((v) => (v.id === id ? { id, ...toStoredView(v.name, layout) } : v)) });
      message.success('Вид обновлён');
    },
    rename: (id, name) => views.save({ ...views.store, views: views.store.views.map((v) => (v.id === id ? { ...v, name: name.trim() } : v)) }),
    remove: (id) => {
      views.save({ ...views.store, views: views.store.views.filter((v) => v.id !== id), startupViewId: views.store.startupViewId === id ? null : views.store.startupViewId });
      if (state.view === `user:${id}`) dispatch({ type: 'markView', ref: 'builtin:overview' });
      message.success('Вид удалён');
    },
    setStartup: (id) => {
      views.save({ ...views.store, startupViewId: id });
      message.success(id ? 'Вид будет открываться при входе' : 'При входе откроется последний применённый вид');
    },
    reset: () => {
      dispatch({ type: 'resetView' });
      announce('Вид «Обзор». Фильтры сброшены');
    },
  };

  // ---------- handlers ----------
  const onSort = (field: SortField, additive: boolean) => {
    const r = clickSort(state.sort, field, additive);
    if (r.overflow) {
      message.info('Можно выбрать два поля');
      setSortOpen(true);
      return;
    }
    dispatch({ type: 'setSort', sort: r.keys });
    announce(describeSort(r.keys));
  };
  const setSort = (s: SortKey[]) => {
    dispatch({ type: 'setSort', sort: s });
    announce(describeSort(s));
  };
  const select = (code: string) => {
    if (code === state.selected) return;
    const exceptions = Object.keys(state.overrides).length > 0 || !!state.pin || zoomDepth(state, GLOBAL) > 0;
    dispatch({ type: 'select', code });
    announce(`Выбран ${eqLabel(code)}`);
    // the global range and comparison carry over; local periods, zoom history and the pinned cursor do not
    if (exceptions) message.info(`Для ${eqLabel(code)} сброшены свои периоды графиков, масштаб и закреплённый курсор`);
  };
  const applyDraft = (d: Draft) => {
    const before = state.sort;
    dispatch({ type: 'applyLayout', plots: d.plots, columns: d.columns });
    setDrawer((x) => ({ ...x, open: false }));
    const dropped = before.filter((k) => k.key !== 'equipment' && k.key !== 'status' && !d.columns.includes(k.key as never));
    announce(`Применено: графиков ${d.plots.length}, столбцов ${d.columns.length}${dropped.length ? '. Сортировка по скрытому столбцу снята' : ''}`);
  };
  const openEventPeriod = (w: MonitorWarning) => {
    const reveal: SignalKey[] = w.source === 'ml' || w.ruleCode === 'ML_RESIDUAL_LEVEL' ? ['E', 'ML_RESIDUAL_LEVEL']
      : isSignalKey(w.ruleCode) ? [w.ruleCode] : [];
    dispatch({ type: 'openEventPeriod', center: w.evidenceHour ?? w.raisedAt ?? modelTo ?? '', modelTo, reveal });
    document.getElementById('trends')?.focus();
    announce(`Период события ${eqLabel(w.equipmentId)}`);
  };

  const feedback = useMemo(() => ({ info: (t: string) => { message.info(t); }, error: (t: string) => { message.error(t); }, announce }), [message, announce]);
  const time = useTimeActions(state, dispatch, modelTo, bounds, feedback);
  const pinGlobal = pinOf(state, GLOBAL);
  // Escape releases a pinned cursor of the linked charts when no dialog, menu or drawer is open
  useEffect(() => {
    if (!state.pin || plot || drawer.open || openLayers > 0) return;
    const on = (e: KeyboardEvent) => {
      if (e.key === 'Escape') dispatch({ type: 'setPin', pin: null });
    };
    document.addEventListener('keydown', on);
    return () => document.removeEventListener('keydown', on);
  }, [state.pin, plot, drawer.open, openLayers]);

  const location = locateSelection(rows, state.selected, { ...state, warningsAvailable });
  const offPage = state.selected && location?.present && !slice.codes.includes(state.selected);
  const filtersActive = !!state.search.trim() || state.tab !== 'all';
  const connection = connectionState({ stompUp: stomp === 'connected', httpFailed: snapshot.error != null, hasData: !!snap, reconciling });
  const disconnected = TRANSPORT_FAILED.includes(connection);
  const selectedRow = state.selected ? byCode.get(state.selected) : undefined;
  // the feed is not current: warnings read as unknown, last known ones are shown as stale, acknowledgement waits
  const contextUnknown = !!context.error || (!!context.data && !context.data.warningsAvailable) || disconnected;

  return (
    <div className="cobalt" data-testid="cobalt">
      <MonitorHeader connection={connection} lastSuccess={snapshot.lastSuccess} modelTo={modelTo} viewRef={state.view}
        viewName={viewName(state.view, views.store)} modified={modified} store={views.store} storageAvailable={views.available}
        actions={viewActions} />

      {(disconnected || (snapshot.error != null && !snap)) && (
        <div className="cb-transport" role="alert" data-testid="transport-note">
          <strong>{connection === 'degraded' ? 'Не удалось обновить данные парка.' : 'Нет связи с сервером.'}</strong>
          <span>
            {snap
              ? <>Показаны последние полученные данные: время модели {mskStamp(snap.modelTo)}, обновлено в {snapshot.lastSuccess ? new Date(snapshot.lastSuccess).toLocaleTimeString('ru-RU') : '—'} (время компьютера). Состояние предупреждений неизвестно, квитирование недоступно.</>
              : 'Данные ещё не получены.'}
          </span>
          <button type="button" className="link-btn" onClick={() => void snapshot.refresh()}>Повторить</button>
        </div>
      )}

      <FleetToolbar tab={state.tab} counts={fleet.counts} search={state.search} optionalColumns={state.layout.columns.length}
        sort={state.sort} sortFields={sortFieldsOf(state.layout.columns)} sortOpen={sortOpen} slice={slice}
        onTab={(t: StatusTab) => dispatch({ type: 'setTab', tab: t })} onSearch={(q) => dispatch({ type: 'setSearch', search: q })}
        onColumns={() => setDrawer({ open: true, tab: 'columns' })} onSort={setSort} onSortOpen={setSortOpen}
        onPage={(page) => dispatch({ type: 'setPage', page })} />

      <div className="cb-filterline">
        {filtersActive && <span data-testid="found">Найдено {fleet.filteredCount} из {fleet.counts.all}</span>}
        {filtersActive && <button type="button" className="link-btn" onClick={() => dispatch({ type: 'clearFilters' })}>Сбросить фильтры</button>}
        {stable.pending && (
          <span className="pending" role="status">Порядок изменился · <button type="button" className="link-btn" onClick={stable.apply}>Обновить</button></span>
        )}
        {!snap?.warningsAvailable && snap && <span style={{ color: '#99550c' }}>Состояние предупреждений неизвестно</span>}
        {state.selected && <button type="button" className="link-btn" onClick={() => document.getElementById('trends')?.focus()}>К графикам</button>}
      </div>

      <FleetTable rows={pageRows} columns={state.layout.columns} sort={state.sort} selected={state.selected} modelTo={modelTo}
        warningsAvailable={warningsAvailable} disconnected={disconnected} skeletonRows={state.pageSize}
        eventHour={snap?.eventHour} loading={snapshot.loading && !snap}
        empty={snap && !rows.length ? 'Нет доступных ТСН' : (
          <>Ничего не найдено. <button type="button" className="link-btn" onClick={() => dispatch({ type: 'clearFilters' })}>Сбросить фильтры</button></>
        )}
        onSort={onSort} onSelect={select} onHoldChange={(kind, on) => setHold((h) => (h[kind] === on ? h : { ...h, [kind]: on }))} />

      <div className="cb-tablefoot">
        <span>
          Строк на странице{' '}
          <Select size="small" value={state.pageSize} aria-label="Строк на странице" style={{ width: 72 }}
            options={PAGE_SIZES.map((n) => ({ value: n, label: String(n) }))} onChange={(n: PageSize) => dispatch({ type: 'setPageSize', pageSize: n })} />
        </span>
        <span>{slice.pageCount > 1 ? `Страница ${slice.page + 1} из ${slice.pageCount}` : ''}</span>
      </div>

      {offPage && location?.present && (
        <div className="cb-offpage" role="status" data-testid="offpage">
          <span>{eqLabel(state.selected)} вне текущей страницы</span>
          <span aria-hidden="true">·</span>
          <button type="button" className="link-btn" onClick={() => dispatch({
            type: 'reveal', clearSearch: location.excludedBySearch, clearTab: location.excludedByTab, page: location.targetPage,
          })}>Показать</button>
        </div>
      )}
      {state.selectionLost && (
        <div className="cb-offpage" role="alert">{eqLabel(state.selectionLost)} больше недоступен. Выберите другой ТСН в таблице.</div>
      )}

      {state.selected && (
        <WarningStrip equipmentId={state.selected} context={context.data} unknown={contextUnknown || !warningsAvailable} loading={context.loading}
          lastKnown={context.lastKnown} onRetry={() => void context.refresh()}
          historical={isHistorical(state)} ack={ack.machine} onAck={(w, h) => ack.request(w, h)} onConfirm={ack.confirm} onCancel={ack.cancel}
          onDismiss={ack.dismiss} onOpenEventPeriod={openEventPeriod} />
      )}

      {state.selected && (
        <TrendOverview equipmentId={state.selected} context={context.data} plots={plots} revealed={state.revealed}
          plotCount={state.layout.plots.length} time={state.time} range={range} compare={state.compare} compareRange={globalB}
          sources={plan.sources} overrides={overrides} pin={pinGlobal} series={series.data} loading={series.loading} error={series.error}
          retrying={series.retrying} bounds={bounds} soloActive={!!state.soloPrev} actions={time}
          onReturnLive={() => { dispatch({ type: 'returnLive' }); announce('Текущие данные'); }}
          onReturnAllLive={() => { dispatch({ type: 'returnAllLive' }); announce('Все графики показывают текущие данные'); }}
          onSyncAll={() => { dispatch({ type: 'clearOverrides' }); announce('Все графики используют общий период'); }}
          onRestoreSet={() => dispatch({ type: 'restoreSet' })}
          onOpenEditor={() => setDrawer({ open: true, tab: 'plots' })} onOpenPlot={setPlot} onRetry={() => void series.refetch()}
          onRetrySeries={(pairs) => void series.retry(pairs)}
          onToTable={() => document.getElementById('fleet-table')?.focus()} />
      )}

      <ParameterDrawer open={drawer.open} tab={drawer.tab} onTab={(t) => setDrawer((d) => ({ ...d, tab: t }))}
        value={state.layout} sort={state.sort} overridden={Object.values(state.overrides).map((o) => o.key)}
        equipmentId={state.selected} extents={context.data?.extents}
        onApply={applyDraft} onClose={() => setDrawer((d) => ({ ...d, open: false }))} />

      {state.selected && (
        <ExpandedPlot k={plot} equipmentId={state.selected} userId={userId} activeCount={selectedRow?.activeCount ?? null}
          warningsKnown={warningsAvailable && !disconnected && selectedRow?.activeCount != null} context={context.data} modelTo={modelTo} bounds={bounds}
          state={state} actions={time} onClose={() => setPlot(null)}
          onSolo={(k) => { dispatch({ type: 'soloPlot', key: k }); setPlot(null); announce(`Показан только «${SIGNALS[k].label}»`); }}
          onRestoreSet={() => dispatch({ type: 'restoreSet' })}
          onExplain={(ts) => state.selected && setExplain({ code: state.selected, ts })}
          onReturnLive={() => dispatch({ type: 'returnLive' })} />
      )}
      <ExplainModal code={explain?.code ?? null} ts={explain?.ts} onClose={() => setExplain(null)} />
      {!snap && snapshot.loading && (
        <section className="cb-trends cb-trend-skel" aria-busy="true" aria-label="Загрузка графиков" data-testid="trend-skeleton">
          {Array.from({ length: 6 }, (_, i) => <span key={i} className="cb-skeleton" style={{ width: `${92 - (i % 3) * 9}%` }} />)}
        </section>
      )}
    </div>
  );
}
