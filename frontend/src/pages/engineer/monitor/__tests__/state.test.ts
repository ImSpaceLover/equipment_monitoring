import { describe, expect, it } from 'vitest';
import { currentLayout, initialState, monitorReducer, MonitorState, resolveWindow, visiblePlots } from '../state';
import { BUILTIN_VIEWS, OVERVIEW_LAYOUT } from '../views';
import { locateSelection, deriveFleet, paginate } from '../fleet';
import { fixtureSnapshot, MODEL_TO } from '../__fixtures__';
import { DEFAULT_COLUMNS } from '../registry';

const run = (s: MonitorState, ...actions: Parameters<typeof monitorReducer>[1][]) => actions.reduce(monitorReducer, s);

describe('monitor reducer', () => {
  it('starts live with no search, filter, pin, override or comparison', () => {
    const s = initialState();
    expect(s.time).toEqual({ mode: 'live', durationMinutes: 1440 });
    expect([s.search, s.tab, s.pin, s.compare, s.overrides]).toEqual(['', 'all', null, null, {}]);
    expect(s.pageSize).toBe(6);
    expect(s.layout.columns).toEqual(DEFAULT_COLUMNS);
  });
  it('keeps the selection across sort, filter and page changes and resets the page', () => {
    let s = run(initialState(), { type: 'select', code: 'TSN-10' }, { type: 'setPage', page: 1 });
    expect(s.page).toBe(1);
    s = monitorReducer(s, { type: 'setSort', sort: [{ key: 'TOP_OIL', direction: 'desc' }] });
    expect([s.selected, s.page]).toEqual(['TSN-10', 0]);
    s = run(s, { type: 'setPage', page: 1 }, { type: 'setSearch', search: 'ТСН-2' });
    expect([s.selected, s.page]).toEqual(['TSN-10', 0]);
    s = run(s, { type: 'setPage', page: 1 }, { type: 'setTab', tab: 'active' });
    expect([s.selected, s.page]).toEqual(['TSN-10', 0]);
    s = run(s, { type: 'setPage', page: 1 }, { type: 'setPageSize', pageSize: 12 });
    expect([s.selected, s.page, s.pageSize]).toEqual(['TSN-10', 0, 12]);
    s = monitorReducer(s, { type: 'clearFilters' });
    expect([s.selected, s.search, s.tab, s.sort[0].key]).toEqual(['TSN-10', '', 'all', 'TOP_OIL']);
  });
  it('changing TSN keeps the global range, clears overrides and the pin', () => {
    let s = run(initialState(), { type: 'select', code: 'TSN-1' }, { type: 'setDuration', minutes: 360 },
      { type: 'setOverride', override: { equipmentId: 'TSN-1', key: 'V', time: { mode: 'live', durationMinutes: 10080 }, compare: null } },
      { type: 'setPin', pin: { ts: MODEL_TO, frozen: { from: MODEL_TO, to: MODEL_TO } } });
    expect(Object.keys(s.overrides)).toEqual(['TSN-1:V']);
    s = monitorReducer(s, { type: 'select', code: 'TSN-2' });
    expect([s.time, s.overrides, s.pin]).toEqual([{ mode: 'live', durationMinutes: 360 }, {}, null]);
  });
  it('applies a layout atomically and drops sort keys of hidden columns (secondary promoted)', () => {
    let s = monitorReducer(initialState(), { type: 'setSort', sort: [{ key: 'TOP_OIL', direction: 'desc' }, { key: 'THETA_H', direction: 'asc' }] });
    s = monitorReducer(s, { type: 'applyLayout', plots: ['K', 'E', 'TOP_OIL'], columns: ['THETA_H'] });
    expect(s.layout).toEqual({ plots: ['E', 'TOP_OIL', 'K'], columns: ['THETA_H'] });
    expect(s.sort).toEqual([{ key: 'THETA_H', direction: 'asc' }]);
    expect(monitorReducer(s, { type: 'applyLayout', plots: [], columns: [] })).toBe(s);
  });
  it('focused presets change plots only; «Сбросить вид» returns to Обзор and keeps the unit', () => {
    let s = run(initialState(), { type: 'select', code: 'TSN-3' }, { type: 'setSort', sort: [{ key: 'TOP_OIL', direction: 'desc' }] },
      { type: 'setSearch', search: 'x' });
    const ml = BUILTIN_VIEWS[1];
    s = monitorReducer(s, { type: 'applyView', ref: 'builtin:ml', layout: ml.layout, plotsOnly: true });
    expect(s.layout.plots).toEqual(ml.layout.plots);
    expect(s.sort).toEqual([{ key: 'TOP_OIL', direction: 'desc' }]);
    s = monitorReducer(s, { type: 'resetView' });
    expect(currentLayout(s)).toEqual(OVERVIEW_LAYOUT);
    expect([s.selected, s.search, s.view]).toEqual(['TSN-3', '', 'builtin:overview']);
  });
  it('«Открыть период события» centres a fixed window and reveals the hidden metric temporarily', () => {
    let s = run(initialState(), { type: 'applyLayout', plots: ['TOP_OIL'], columns: [] }, { type: 'setDuration', minutes: 360 });
    s = monitorReducer(s, { type: 'openEventPeriod', center: '2026-07-10T05:00:00Z', modelTo: MODEL_TO, reveal: ['E', 'TOP_OIL'] });
    expect(s.time).toMatchObject({ mode: 'fixed', range: { from: '2026-07-10T02:00:00Z', to: '2026-07-10T08:00:00Z' } });
    expect(resolveWindow(s.time, MODEL_TO)).toEqual({ from: '2026-07-10T02:00:00Z', to: '2026-07-10T08:00:00Z' });
    expect(visiblePlots(s)).toEqual(['TOP_OIL', 'E']);
    expect(s.layout.plots).toEqual(['TOP_OIL']);
    s = monitorReducer(s, { type: 'returnLive' });
    expect([s.time, s.revealed]).toEqual([{ mode: 'live', durationMinutes: 360 }, []]);
  });
  it('clamps an event window at the watermark', () => {
    const s = monitorReducer(initialState(), { type: 'openEventPeriod', center: '2026-07-10T08:00:00Z', modelTo: MODEL_TO, reveal: [] });
    expect(resolveWindow(s.time, MODEL_TO)).toEqual({ from: '2026-07-09T09:00:00Z', to: MODEL_TO });
  });
  it('rolling window ends at modelTo; no watermark → no live window', () => {
    expect(resolveWindow({ mode: 'live', durationMinutes: 360 }, MODEL_TO)).toEqual({ from: '2026-07-10T03:00:00Z', to: MODEL_TO });
    expect(resolveWindow({ mode: 'live', durationMinutes: 360 }, null)).toBeNull();
  });
});

describe('UI-02 · selection outside the page', () => {
  const rows = fixtureSnapshot(DEFAULT_COLUMNS).rows;
  const opts = { tab: 'all' as const, search: '', sort: [], warningsAvailable: true, pageSize: 6, page: 0 };
  it('T01 · TSN-10 lives on page two in equipment order', () => {
    const { order } = deriveFleet(rows, opts);
    expect(paginate(order, 1, 6).codes).toContain('TSN-10');
    expect(locateSelection(rows, 'TSN-10', opts)).toEqual({ present: true, excludedByTab: false, excludedBySearch: false, targetPage: 1 });
  });
  it('«Показать» clears only the filters that exclude it', () => {
    expect(locateSelection(rows, 'TSN-10', { ...opts, tab: 'active' })).toMatchObject({ excludedByTab: true, excludedBySearch: false });
    expect(locateSelection(rows, 'TSN-1', { ...opts, tab: 'active', search: 'ТСН-9' })).toMatchObject({ excludedByTab: false, excludedBySearch: true, targetPage: 0 });
    expect(locateSelection(rows, 'TSN-99', opts)).toEqual({ present: false });
  });
  it('clamps the page index after deletions', () => {
    expect(paginate(['a', 'b'], 5, 6)).toMatchObject({ page: 0, from: 1, to: 2, total: 2 });
  });
});
