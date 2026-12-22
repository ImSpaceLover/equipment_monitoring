import { describe, expect, it } from 'vitest';
import { comparePoints, counterpart, coverageText, exceedText, formatDelta, pointValueText, statLabel } from '../compare';
import { compareRange } from '../time';
import { expandedRequest, mergeSeries, overviewPlan, retryWindows, sparkGeometry } from '../series';
import type { SeriesDto, SeriesPointDto } from '../types';

const A = { from: '2026-07-10T03:00:00Z', to: '2026-07-10T09:00:00Z' };
const B = compareRange(A, { preset: 'day' })!;
const p = (ts: string, to: string, value: number | null, extra: Partial<SeriesPointDto> = {}): SeriesPointDto => ({
  ts, to, value, quality: value === null ? 'missing' : 'valid', valid: value === null ? 0 : 5, expected: 5, invalid: 0, restored: 0, ...extra,
});
const ctx = { A, B };

describe('T10 · Figure 3: Δ = A − B on unrounded values, rounded once', () => {
  const a = p('2026-07-10T06:00:00Z', '2026-07-10T06:05:00Z', 94.3, { min: 93.9, max: 94.7 });
  const b = p('2026-07-09T06:00:00Z', '2026-07-09T06:05:00Z', 85.8, { min: 85.5, max: 86.1 });
  it('94,3 − 85,8 = +8,5 °C with full coverage', () => {
    const r = comparePoints('THETA_H', a, b, ctx);
    expect(r).toMatchObject({ kind: 'delta', text: '+8,5\u00a0°C' });
    expect(pointValueText('THETA_H', a)).toBe('94,3\u00a0°C');
    expect(coverageText('THETA_H', a)).toBe('5 из 5 минут');
    expect(statLabel('THETA_H', { windowId: 'A', key: 'THETA_H', stat: 'mean', points: [] })).toBe('Среднее');
  });
  it('rounds once: 71,44 − 71,36 shows +0,1 (not +0,0 from rounded parts)', () => {
    const r = comparePoints('TOP_OIL', { ...a, value: 71.44 }, { ...b, value: 71.36 }, ctx);
    expect(r).toMatchObject({ kind: 'delta', text: '+0,1\u00a0°C' });
    expect(comparePoints('TOP_OIL', { ...a, value: 71.41 }, { ...b, value: 71.44 }, ctx)).toMatchObject({ text: '0,0\u00a0°C' });
  });
  it('percentage points for the resource percentage, a true minus for negatives', () => {
    expect(formatDelta('REMAINING_LIFE_PCT', -2)).toBe('\u22122\u00a0п. п.');
    expect(comparePoints('REMAINING_LIFE_PCT', { ...a, value: 58 }, { ...b, value: 60 }, ctx)).toMatchObject({ text: '\u22122\u00a0п. п.' });
  });
  it('state pairs for fans, tap position and ML level; no fractional switches', () => {
    expect(comparePoints('FANS_ON', { ...a, value: 1 }, { ...b, value: 0 }, ctx)).toMatchObject({ kind: 'states', text: 'Вкл. / Выкл.' });
    expect(comparePoints('TAP_POS', { ...a, value: 9 }, { ...b, value: 9 }, ctx)).toMatchObject({ kind: 'states', text: '9 в обоих периодах' });
    const h = (ts: string, to: string, v: number) => p(ts, to, v, { valid: 1, expected: 1, modelVersion: 'v7' });
    expect(comparePoints('ML_RESIDUAL_LEVEL', h('2026-07-10T06:00:00Z', '2026-07-10T07:00:00Z', 3), h('2026-07-09T06:00:00Z', '2026-07-09T07:00:00Z', 1), ctx))
      .toMatchObject({ kind: 'states', text: '3 / 1' });
  });
  it('B is found at the same elapsed offset, with its own date', () => {
    expect(counterpart(a, A, B, [b])).toBe(b);
  });
});

describe('T11 · every suppressed difference has a reason', () => {
  const a = p('2026-07-10T06:00:00Z', '2026-07-10T06:05:00Z', 94.3);
  const b = p('2026-07-09T06:00:00Z', '2026-07-09T06:05:00Z', 85.8);
  const reason = (r: ReturnType<typeof comparePoints>) => (r.kind === 'suppressed' ? r.reason : null);
  it('missing and partial coverage', () => {
    expect(reason(comparePoints('THETA_H', a, null, ctx))).toBe('Нет интервала в периоде B');
    expect(reason(comparePoints('THETA_H', a, { ...b, value: null, quality: 'missing', valid: 0 }, ctx))).toBe('Нет данных в периоде B');
    expect(reason(comparePoints('THETA_H', { ...a, quality: 'partial', valid: 4 }, b, ctx))).toBe('Неполный интервал A: 4 из 5 минут');
  });
  it('restored, derived and mixed provenance', () => {
    expect(reason(comparePoints('TOP_OIL', { ...a, value: null, quality: 'restored', restoredValue: 70.1, valid: 0, restored: 5 }, b, ctx)))
      .toBe('В периоде A только восстановленные данные');
    expect(reason(comparePoints('TOP_OIL', a, { ...b, restored: 1 }, ctx))).toBe('В интервале B есть восстановленные данные');
    expect(reason(comparePoints('E', { ...a, derived: true }, b, ctx))).toBe('Значение A восстановлено по архиву, а не выдано моделью');
  });
  const ha = (v: string | null, extra: Partial<SeriesPointDto> = {}) => p('2026-07-10T06:00:00Z', '2026-07-10T07:00:00Z', 69.9, { valid: 1, expected: 1, modelVersion: v, ...extra });
  const hb = (v: string | null, extra: Partial<SeriesPointDto> = {}) => p('2026-07-09T06:00:00Z', '2026-07-09T07:00:00Z', 68.2, { valid: 1, expected: 1, modelVersion: v, ...extra });
  it('differently versioned and mixed ML data', () => {
    expect(reason(comparePoints('ML_PREDICTED', ha('v7'), hb('v6'), ctx))).toBe('Разные версии ML-модели: v7 в A и v6 в B');
    expect(reason(comparePoints('ML_PREDICTED', ha('mixed'), hb('v7'), ctx))).toBe('В интервале A разные версии ML-модели');
    expect(reason(comparePoints('ML_PREDICTED', ha(null, { mixedVersions: true }), hb('v7'), ctx))).toBe('В интервале A разные версии ML-модели');
    expect(reason(comparePoints('ML_PREDICTED', ha('v7'), hb(null, { provenance: 'legacy' }), ctx))).toBe('Версия ML-модели за час B не записана');
    expect(comparePoints('ML_PREDICTED', ha('v7'), hb('v7'), ctx)).toMatchObject({ kind: 'delta', text: '+1,70\u00a0°C' });
  });
  it('an unaligned hourly sample is not shifted: different relative start → reason with «Выровняйте по часам»', () => {
    const Bc = compareRange(A, { preset: 'custom', customFrom: '2026-07-09T02:30:00Z' })!;
    const b30 = p('2026-07-09T05:00:00Z', '2026-07-09T06:00:00Z', 68.2, { valid: 1, expected: 1, modelVersion: 'v7' });
    expect(counterpart(ha('v7'), A, Bc, [b30])).toBe(b30);
    const r = reason(comparePoints('ML_PREDICTED', ha('v7'), b30, { A, B: Bc }));
    expect(r).toBe('Часы A и B начинаются в разное время от начала периода (+03:00 и +02:30). Выровняйте по часам');
    expect(reason(comparePoints('ML_PREDICTED', { ...ha('v7'), value: null, edge: true }, b30, { A, B: Bc }))).toBe('Неполный час на границе периода A');
  });
  it('different steps or units', () => {
    const sa: SeriesDto = { windowId: 'A', key: 'THETA_H', stepSeconds: 300, unit: 'degC', points: [] };
    expect(reason(comparePoints('THETA_H', a, b, { ...ctx, seriesA: sa, seriesB: { ...sa, windowId: 'B', stepSeconds: 60 } }))).toBe('Разный шаг агрегации в A и B');
    expect(reason(comparePoints('THETA_H', a, b, { ...ctx, seriesA: sa, seriesB: { ...sa, windowId: 'B', stepSeconds: 300.0, unit: 'K' } }))).toBe('Несовместимые единицы измерения');
  });
});

describe('T12/T13 · display rules of steps, counts and ML evidence', () => {
  it('«4 ч из 6» only for six consecutive hours; partial and gapped windows are labelled; unknown stays unknown', () => {
    expect(exceedText({ value: 4, exceedCount: 4, windowSize: 6, windowContinuous: true })).toBe('4 ч из 6');
    expect(exceedText({ value: 4, exceedCount: 4, windowSize: 5, windowContinuous: true })).toBe('4 из 5 наблюдений');
    expect(exceedText({ value: 1, exceedCount: 1, windowSize: 6, windowContinuous: false })).toBe('Окно с пропусками · 1 из 6 наблюдений');
    expect(exceedText({ value: null, exceedCount: null, windowSize: null, windowContinuous: null })).toBe('Число превышений не записано');
    expect(exceedText({ value: 4.0, windowSize: 6.0, windowContinuous: true })).toBe('4 ч из 6');
  });
  it('fans are drawn as 0/1 steps and unknown event periods stay empty (no zero bar)', () => {
    const range = { from: '2026-07-10T08:00:00Z', to: '2026-07-10T09:00:00Z' };
    const ev: SeriesDto = {
      windowId: 'A', key: 'EVENT_COUNT', stat: 'count', points: [
        { ts: '2026-07-10T08:00:00Z', to: '2026-07-10T08:30:00Z', value: 2, quality: 'valid' },
        { ts: '2026-07-10T08:30:00Z', to: '2026-07-10T09:00:00Z', value: null, quality: 'missing', reason: 'no_event_coverage' },
      ],
    };
    const g = sparkGeometry('EVENT_COUNT', ev, range, 100, 30);
    expect(g.bars).toHaveLength(1);
    const fans: SeriesDto = { windowId: 'A', key: 'FANS_ON', points: [
      { ts: '2026-07-10T08:00:00Z', to: '2026-07-10T08:30:00Z', value: 0, quality: 'valid', changeCount: 1 },
      { ts: '2026-07-10T08:30:00Z', to: '2026-07-10T09:00:00Z', value: 1.0, quality: 'valid' },
    ] };
    expect(sparkGeometry('FANS_ON', fans, range, 100, 30)).toMatchObject({ yMin: 0, yMax: 1 });
    expect(pointValueText('FANS_ON', fans.points[1])).toBe('Вкл.');
  });
});

describe('ENG-01 · request planning', () => {
  const G = { range: A, compare: B };
  it('linked plots share A and B (compareTo); each own period gets its own, grouped, window', () => {
    const week = { from: '2026-07-03T09:00:00Z', to: '2026-07-10T09:00:00Z' };
    const plan = overviewPlan(['TOP_OIL', 'THETA_H', 'V', 'L'], G, { V: { range: week, compare: null }, L: { range: week, compare: null } });
    expect(plan.windows.map((w) => [w.id, w.keys, w.compareTo ?? null])).toEqual([
      ['A', ['TOP_OIL', 'THETA_H'], null], ['B', ['TOP_OIL', 'THETA_H'], 'A'], ['L1', ['V', 'L'], null],
    ]);
    expect(plan.sources.V).toEqual({ a: 'L1', b: null, range: week, compare: null });
    expect(plan.windows.every((w) => w.maxPoints === 240)).toBe(true);
  });
  it('expanded chart: same step for A and B, minute overlays in their own window, ≤ 1 200 points', () => {
    const r = expandedRequest('THETA_H', ['TOP_OIL'], A, B, 300);
    expect(r.windows).toEqual([
      { id: 'A', keys: ['THETA_H', 'TOP_OIL'], from: A.from, to: A.to, stepSeconds: 300, maxPoints: 1200 },
      { id: 'B', compareTo: 'A', keys: ['THETA_H'], from: B.from, to: B.to, stepSeconds: 300, maxPoints: 1200 },
    ]);
    const ml = expandedRequest('ML_PREDICTED', ['TOP_OIL'], A, null);
    expect(ml.windows.map((w) => [w.id, w.keys, w.stepSeconds])).toEqual([['A', ['ML_PREDICTED'], 3600], ['A2', ['TOP_OIL'], 60]]);
  });
  it('a retry asks only for the failed series (B brings its grid window) and merges by window and key', () => {
    const plan = overviewPlan(['TOP_OIL', 'K'], G, {});
    expect(retryWindows(plan.windows, [{ windowId: 'B', key: 'K' }]).map((w) => [w.id, w.keys])).toEqual([['A', ['K']], ['B', ['K']]]);
    const base = { equipmentId: 'TSN-1', series: [{ windowId: 'A', key: 'TOP_OIL', points: [] }], errors: [{ windowId: 'A', key: 'K', code: 'unavailable', retryable: true }] };
    const patch = { equipmentId: 'TSN-1', series: [{ windowId: 'A', key: 'K', points: [] }], errors: [] };
    expect(mergeSeries(base, patch, [{ windowId: 'A', key: 'K' }])).toEqual({
      equipmentId: 'TSN-1', series: [{ windowId: 'A', key: 'TOP_OIL', points: [] }, { windowId: 'A', key: 'K', points: [] }], errors: [],
    });
  });
});
