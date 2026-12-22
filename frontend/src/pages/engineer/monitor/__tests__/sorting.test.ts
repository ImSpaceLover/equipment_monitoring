import { describe, expect, it } from 'vitest';
import { clickSort, compareRows, cycleDirection, describeSort, naturalCompare, sanitizeSort, sortRows, SortKey } from '../sorting';
import { deriveFleet, paginate } from '../fleet';
import { fixtureSnapshot, row, val } from '../__fixtures__';
import { DEFAULT_COLUMNS } from '../registry';

const ctx = { warningsAvailable: true };
const codes = (rows: { equipmentId: string }[]) => rows.map((r) => r.equipmentId);

describe('naturalCompare', () => {
  it('orders numeric suffixes naturally', () => {
    expect(['TSN-10', 'TSN-2', 'TSN-1', 'TSN-12'].sort(naturalCompare)).toEqual(['TSN-1', 'TSN-2', 'TSN-10', 'TSN-12']);
  });
});

describe('T05 · one comparator over the whole snapshot', () => {
  // 100.0 on page two (TSN-11) and 99.9 on page one (TSN-2), stale 120 (TSN-12) and null (TSN-7)
  const snap = fixtureSnapshot(['THETA_H', 'TOP_OIL']);
  it('ranks 100.0 first descending even though it is on page two in equipment order', () => {
    const byCode = deriveFleet(snap.rows, { tab: 'all', search: '', sort: [], warningsAvailable: true });
    expect(paginate(byCode.order, 1, 6).codes).toContain('TSN-11');
    expect(paginate(byCode.order, 0, 6).codes).toContain('TSN-2');
    const desc = deriveFleet(snap.rows, { tab: 'all', search: '', sort: [{ key: 'THETA_H', direction: 'desc' }], warningsAvailable: true });
    expect(desc.order.slice(0, 2)).toEqual(['TSN-11', 'TSN-2']);
  });
  it('keeps stale and missing last in both directions', () => {
    for (const direction of ['desc', 'asc'] as const) {
      const o = deriveFleet(snap.rows, { tab: 'all', search: '', sort: [{ key: 'THETA_H', direction }], warningsAvailable: true }).order;
      expect(o.slice(-2)).toEqual(['TSN-12', 'TSN-7']);
    }
    const asc = deriveFleet(snap.rows, { tab: 'all', search: '', sort: [{ key: 'THETA_H', direction: 'asc' }], warningsAvailable: true }).order;
    expect(asc.slice(-4, -2)).toEqual(['TSN-2', 'TSN-11']);
  });
  it('compares unrounded values: 71.44 before 71.41 although both display 71,4', () => {
    const rows = [row('TSN-2', 'TOP_OIL', val(71.41)), row('TSN-1', 'TOP_OIL', val(71.44))];
    expect(codes(sortRows(rows, [{ key: 'TOP_OIL', direction: 'desc' }], ctx))).toEqual(['TSN-1', 'TSN-2']);
    expect(codes(sortRows(rows, [{ key: 'TOP_OIL', direction: 'asc' }], ctx))).toEqual(['TSN-2', 'TSN-1']);
  });
  it('puts an explicitly marked valid fallback among current values', () => {
    const rows = [
      row('TSN-1', 'TOP_OIL', val(60)),
      row('TSN-2', 'TOP_OIL', val(69.7, { source: 'thermal', sourceKey: 'THETA_O_CALC', reason: 'no_measurement' })),
      row('TSN-3', 'TOP_OIL', val(120, { stale: true })),
      row('TSN-4', 'TOP_OIL', val(null)),
      row('TSN-5', 'TOP_OIL', val(80, { quality: 'invalid' })),
    ];
    expect(codes(sortRows(rows, [{ key: 'TOP_OIL', direction: 'desc' }], ctx))).toEqual(['TSN-2', 'TSN-1', 'TSN-3', 'TSN-4', 'TSN-5']);
    expect(codes(sortRows(rows, [{ key: 'TOP_OIL', direction: 'asc' }], ctx))).toEqual(['TSN-1', 'TSN-2', 'TSN-3', 'TSN-4', 'TSN-5']);
  });
  it('breaks equal values by natural code order', () => {
    const rows = [row('TSN-10', 'TOP_OIL', val(65.1)), row('TSN-8', 'TOP_OIL', val(65.1)), row('TSN-2', 'TOP_OIL', val(65.1))];
    expect(codes(sortRows(rows, [{ key: 'TOP_OIL', direction: 'desc' }], ctx))).toEqual(['TSN-2', 'TSN-8', 'TSN-10']);
  });
  it('treats switches as 0/1 and E by signed value', () => {
    const rows = [row('TSN-1', 'E', val(-1.5)), row('TSN-2', 'E', val(0.2)), row('TSN-3', 'E', val(1.1))];
    expect(codes(sortRows(rows, [{ key: 'E', direction: 'desc' }], ctx))).toEqual(['TSN-3', 'TSN-2', 'TSN-1']);
    const fans = [row('TSN-1', 'FANS_ON', val(false)), row('TSN-2', 'FANS_ON', val(true))];
    expect(codes(sortRows(fans, [{ key: 'FANS_ON', direction: 'desc' }], ctx))).toEqual(['TSN-2', 'TSN-1']);
  });
});

describe('status ordering', () => {
  const s = (code: string, active: number | null, ack: number | null, level: number | null) =>
    row(code, 'TOP_OIL', val(1), { activeCount: active, acknowledgedCount: ack, maxActiveLevel: level });
  const rows = [s('TSN-1', 0, 0, null), s('TSN-2', 1, 0, 4), s('TSN-3', 0, 1, null), s('TSN-4', 2, 0, 1), s('TSN-5', null, null, null), s('TSN-6', 1, 1, 3)];
  it('active 4 → 3 → 2 → 1 → acknowledged only → normal, unknown last', () => {
    expect(codes(sortRows(rows, [{ key: 'status', direction: 'desc' }], ctx))).toEqual(['TSN-2', 'TSN-6', 'TSN-4', 'TSN-3', 'TSN-1', 'TSN-5']);
    expect(codes(sortRows(rows, [{ key: 'status', direction: 'asc' }], ctx)).pop()).toBe('TSN-5');
  });
});

describe('T06 · two keys', () => {
  const snap = fixtureSnapshot(DEFAULT_COLUMNS);
  const keys: SortKey[] = [{ key: 'status', direction: 'desc' }, { key: 'TOP_OIL', direction: 'desc' }];
  it('sorts by active level then hottest oil; ties use natural code order', () => {
    const o = deriveFleet(snap.rows, { tab: 'all', search: '', sort: keys, warningsAvailable: true }).order;
    expect(o.slice(0, 4)).toEqual(['TSN-1', 'TSN-3', 'TSN-9', 'TSN-5']);
  });
  it('Shift path and the sort editor produce the same keys', () => {
    let k = clickSort([], 'status', false).keys;
    k = clickSort(k, 'TOP_OIL', true).keys;
    expect(k).toEqual(keys);
    expect(sanitizeSort(keys, DEFAULT_COLUMNS)).toEqual(keys);
  });
  it('search «ТСН-2» combines with the status tab', () => {
    expect(deriveFleet(snap.rows, { tab: 'all', search: 'ТСН-2', sort: keys, warningsAvailable: true }).order).toEqual(['TSN-2']);
    expect(deriveFleet(snap.rows, { tab: 'all', search: 'TSN-2', sort: keys, warningsAvailable: true }).order).toEqual(['TSN-2']);
    expect(deriveFleet(snap.rows, { tab: 'active', search: 'ТСН-2', sort: keys, warningsAvailable: true }).order).toEqual([]);
    expect(deriveFleet(snap.rows, { tab: 'all', search: 'тсн-1', sort: [], warningsAvailable: true }).order).toEqual(['TSN-1']);
    expect(deriveFleet(snap.rows, { tab: 'all', search: 'Энергоблок 1', sort: [], warningsAvailable: true }).order).toEqual(['TSN-1', 'TSN-2']);
  });
});

describe('header click cycles', () => {
  it('numeric desc → asc → off, equipment asc → desc → off', () => {
    expect(cycleDirection('TOP_OIL', undefined)).toBe('desc');
    expect(cycleDirection('TOP_OIL', 'desc')).toBe('asc');
    expect(cycleDirection('TOP_OIL', 'asc')).toBeNull();
    expect(cycleDirection('equipment', undefined)).toBe('asc');
    expect(cycleDirection('equipment', 'asc')).toBe('desc');
    expect(cycleDirection('equipment', 'desc')).toBeNull();
  });
  it('plain click replaces, Shift adds a second key, a third overflows', () => {
    let r = clickSort([{ key: 'TOP_OIL', direction: 'desc' }], 'THETA_H', false);
    expect(r.keys).toEqual([{ key: 'THETA_H', direction: 'desc' }]);
    r = clickSort(r.keys, 'TOP_OIL', true);
    expect(r.keys.map((k) => k.key)).toEqual(['THETA_H', 'TOP_OIL']);
    const third = clickSort(r.keys, 'status', true);
    expect(third.overflow).toBe(true);
    expect(third.keys).toBe(r.keys);
    // removing the primary promotes the secondary
    let p = clickSort(r.keys, 'THETA_H', true);
    p = clickSort(p.keys, 'THETA_H', true);
    expect(p.keys).toEqual([{ key: 'TOP_OIL', direction: 'desc' }]);
  });
  it('describes both keys and priority', () => {
    expect(describeSort([{ key: 'status', direction: 'desc' }, { key: 'TOP_OIL', direction: 'desc' }]))
      .toBe('Сортировка: Состояние сначала тревожные, затем Масло по убыванию');
  });
  it('compareRows final tie-break is the code', () => {
    expect(compareRows(row('TSN-2', 'TOP_OIL', val(null)), row('TSN-10', 'TOP_OIL', val(null)), [{ key: 'TOP_OIL', direction: 'desc' }], ctx)).toBeLessThan(0);
  });
});
