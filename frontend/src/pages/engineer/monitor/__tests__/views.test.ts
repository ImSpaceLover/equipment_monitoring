import { describe, expect, it } from 'vitest';
import {
  BUILTIN_VIEWS, emptyStore, isModified, OVERVIEW_LAYOUT, parseStore, sanitizeLayout, startupLayout, storageKey,
  StorageLike, toStoredView, validateName, ViewPersistence,
} from '../views';

class MemoryStorage implements StorageLike {
  data = new Map<string, string>();
  getItem(k: string) { return this.data.get(k) ?? null; }
  setItem(k: string, v: string) { this.data.set(k, v); }
}

describe('T03 · view validation and persistence', () => {
  it('stores exactly the documented JSON shape', () => {
    const v = toStoredView('  Утренняя проверка ', {
      plots: ['TOP_OIL', 'THETA_H', 'ML_PREDICTED', 'E', 'ML_RESIDUAL_LEVEL'],
      columns: ['RATED_POWER_MVA', 'TOP_OIL', 'THETA_H', 'REMAINING_LIFE_PCT'],
      sort: [{ key: 'TOP_OIL', direction: 'desc' }], pageSize: 6, liveDurationMinutes: 1440,
    });
    expect(v).toEqual({
      schemaVersion: 1, name: 'Утренняя проверка',
      plots: ['TOP_OIL', 'THETA_H', 'ML_PREDICTED', 'E', 'ML_RESIDUAL_LEVEL'],
      columns: ['RATED_POWER_MVA', 'TOP_OIL', 'THETA_H', 'REMAINING_LIFE_PCT'],
      sort: [{ key: 'TOP_OIL', direction: 'desc' }], pageSize: 6, liveDurationMinutes: 1440,
    });
  });
  it('validates names: trimmed, 1–48 chars, unique ignoring case', () => {
    expect(validateName('   ', [])).toBe('Введите название');
    expect(validateName('x'.repeat(49), [])).toMatch(/48/);
    expect(validateName('x'.repeat(48), [])).toBeNull();
    expect(validateName(' утренняя ПРОВЕРКА ', [{ id: 'a', name: 'Утренняя проверка' }])).toMatch(/уже есть/);
    expect(validateName('Утренняя проверка', [{ id: 'a', name: 'Утренняя проверка' }], 'a')).toBeNull();
    expect(validateName('обзор', [])).toMatch(/встроенный/);
  });
  it('skips removed metric IDs, removes duplicates, validates sort keys and falls back', () => {
    const l = sanitizeLayout({
      plots: ['E', 'TOP_OIL', 'GONE', 'TOP_OIL', 'K'], columns: ['TOP_OIL', 'TOP_OIL', 'OLD'],
      sort: [{ key: 'THETA_H', direction: 'desc' }, { key: 'TOP_OIL', direction: 'up' }, { key: 'equipment', direction: 'asc' }],
      pageSize: 7, liveDurationMinutes: 5,
    });
    // group order is fixed, order inside a group is the user's
    expect(l.plots).toEqual(['E', 'TOP_OIL', 'K']);
    expect(l.columns).toEqual(['TOP_OIL']);
    expect(l.sort).toEqual([{ key: 'equipment', direction: 'asc' }]);
    expect(l.pageSize).toBe(6);
    expect(l.liveDurationMinutes).toBe(1440);
    expect(sanitizeLayout({ plots: ['NOPE'] }).plots).toHaveLength(18);
  });
  it('ignores foreign schema versions and broken JSON', () => {
    expect(parseStore('{')).toEqual(emptyStore());
    expect(parseStore(JSON.stringify({ schemaVersion: 2, views: [{ id: 'a', name: 'x' }] }))).toEqual(emptyStore());
  });
  it('keeps at most 20 views and drops duplicate names', () => {
    const views = Array.from({ length: 25 }, (_, i) => ({ id: `v${i}`, name: i === 1 ? 'Вид 0' : `Вид ${i}`, ...OVERVIEW_LAYOUT }));
    const s = parseStore(JSON.stringify({ schemaVersion: 1, views, startupViewId: 'v3', last: null }));
    expect(s.views).toHaveLength(20);
    expect(s.views.map((v) => v.name)).not.toContain('Вид 0 ');
    expect(s.startupViewId).toBe('v3');
  });
  it('persists per deployment and user; the second user gets defaults', () => {
    const storage = new MemoryStorage();
    const a = new ViewPersistence('host:4173', 'engineer', storage);
    const store = emptyStore();
    store.views.push({ id: 'x', ...toStoredView('Мой', { ...OVERVIEW_LAYOUT, plots: ['TOP_OIL'] }) });
    store.startupViewId = 'x';
    expect(a.save(store)).toBe(true);
    expect(startupLayout(new ViewPersistence('host:4173', 'engineer', storage).load()).layout.plots).toEqual(['TOP_OIL']);
    const b = new ViewPersistence('host:4173', 'admin', storage).load();
    expect(b.views).toEqual([]);
    expect(startupLayout(b)).toEqual({ ref: 'builtin:overview', layout: OVERVIEW_LAYOUT });
    expect(storage.data.has(storageKey('host:4173', 'engineer'))).toBe(true);
    expect([...storage.data.values()].join()).not.toMatch(/search|token|value"/);
  });
  it('defaults to the last applied layout unless a startup view is chosen; deleted startup → Обзор', () => {
    const s = emptyStore();
    s.last = { ref: 'builtin:ml', layout: { ...OVERVIEW_LAYOUT, plots: BUILTIN_VIEWS[1].layout.plots } };
    expect(startupLayout(s).ref).toBe('builtin:ml');
    s.last = { ref: 'user:gone', layout: OVERVIEW_LAYOUT };
    expect(startupLayout(s).ref).toBe('builtin:overview');
  });
  it('reports unavailable storage', () => {
    const broken: StorageLike = { getItem: () => { throw new Error('denied'); }, setItem: () => { throw new Error('denied'); } };
    const p = new ViewPersistence('h', 'u', broken);
    expect(p.load()).toEqual(emptyStore());
    expect(p.save(emptyStore())).toBe(false);
    expect(p.available).toBe(false);
    expect(new ViewPersistence('h', 'u', null).available).toBe(false);
  });
  it('«Изменён» compares plots only for focused presets', () => {
    const ml = BUILTIN_VIEWS[1];
    expect(isModified({ ...OVERVIEW_LAYOUT, plots: ml.layout.plots, columns: ['TOP_OIL'] }, ml)).toBe(false);
    expect(isModified({ ...OVERVIEW_LAYOUT, columns: ['TOP_OIL'] }, BUILTIN_VIEWS[0])).toBe(true);
    expect(isModified(OVERVIEW_LAYOUT, BUILTIN_VIEWS[0])).toBe(false);
  });
});
