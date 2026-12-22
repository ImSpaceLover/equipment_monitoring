import { describe, expect, it } from 'vitest';
import { describeCell, statusOf } from '../quality';
import { centredRange, formatNumber, formatWithUnit, inRange, intervalLabel, mskStamp, rollingRange } from '../format';
import { applyLive } from '../live';
import { restingValue, sparkGeometry, overviewRequest } from '../series';
import { fixtureSnapshot, MODEL_TO, row, val } from '../__fixtures__';
import { matchesSignal, SIGNAL_KEYS } from '../registry';
import type { SeriesDto } from '../types';

describe('number formatting', () => {
  it('uses Russian grouping, decimal comma and a true minus', () => {
    expect(formatNumber(1524.4, 0)).toBe('1\u202f524');
    expect(formatNumber(4320000, 0)).toBe('4\u202f320\u202f000');
    expect(formatNumber(10.48, 2)).toBe('10,48');
    expect(formatNumber(-1.42, 2, { signed: true })).toBe('\u22121,42');
    expect(formatNumber(1.42, 2, { signed: true })).toBe('+1,42');
    expect(formatNumber(-0.001, 2, { signed: true })).toBe('0,00');
    expect(formatWithUnit('TOP_OIL', 71.44)).toBe('71,4\u00a0°C');
    expect(formatWithUnit('FANS_ON', true)).toBe('Вкл.');
    expect(formatWithUnit('K', 0.79)).toBe('0,79');
  });
});

describe('TIME-01 · model time in MSK regardless of the browser zone', () => {
  it('labels MSK with a four-digit year and 24 h', () => {
    expect(mskStamp(MODEL_TO)).toBe('10.07.2026 · 12:00 МСК');
    expect(intervalLabel('2026-07-10T08:00:00Z', '2026-07-10T09:00:00Z')).toBe('11:00–12:00 МСК');
  });
  it('maps 06:00–12:00 MSK to [03:00Z, 09:00Z) and keeps ranges half-open', () => {
    const r = rollingRange(MODEL_TO, 360);
    expect(r).toEqual({ from: '2026-07-10T03:00:00Z', to: '2026-07-10T09:00:00Z' });
    expect(['2026-07-10T02:59:00Z', '2026-07-10T03:00:00Z', '2026-07-10T08:59:00Z', '2026-07-10T09:00:00Z'].map((t) => inRange(t, r)))
      .toEqual([false, true, true, false]);
    expect(centredRange('2026-07-10T08:30:00Z', 60, MODEL_TO)).toEqual({ from: '2026-07-10T08:00:00Z', to: MODEL_TO });
  });
});

describe('TAB-04 · cell display rules', () => {
  it('shows a current value with full precision on inspection', () => {
    const c = describeCell('TOP_OIL', val(71.4371), MODEL_TO);
    expect([c.state, c.text, c.unit]).toEqual(['current', '71,4', '°C']);
    expect(c.details).toContain('Точное значение 71,4371 °C');
    expect(c.details[0]).toBe('Данные из АСУ ТП');
    expect(c.details).toContain('Время источника 10.07.2026 11:59 МСК');
  });
  it('labels an oil fallback «расчёт» with its explanation', () => {
    const c = describeCell('TOP_OIL', val(69.7, { source: 'thermal', sourceKey: 'THETA_O_CALC', reason: 'no_measurement' }), MODEL_TO);
    expect([c.state, c.text, c.badge, c.reason]).toEqual(['fallback', '69,7', 'расчёт', 'Нет измерения АСУ ТП · показана расчётная температура']);
    expect(c.details[0]).toBe('Рассчитано системой');
  });
  it('marks a stale value «устарело» with elapsed model time', () => {
    const c = describeCell('THETA_H', val(120, { ts: '2026-07-10T08:50:00Z', stale: true }), MODEL_TO);
    expect([c.state, c.text, c.badge, c.reason]).toEqual(['stale', '120,0', 'устарело', 'устарело · 9 мин']);
  });
  it('shows «—» with a reason for missing or invalid readings', () => {
    expect(describeCell('TOP_OIL', val(null, { reason: 'no_measurement' }), MODEL_TO)).toMatchObject({ text: '—', reason: 'Нет измерения АСУ ТП' });
    expect(describeCell('TOP_OIL', val(55, { quality: 'invalid' }), MODEL_TO)).toMatchObject({ text: '—', reason: 'Недостоверно' });
    expect(describeCell('EVENT_COUNT', val(null, { reason: 'no_event_coverage' }), MODEL_TO).reason).toBe('Нет данных о работе канала событий');
    expect(describeCell('TOP_OIL', undefined, MODEL_TO).text).toBe('—');
  });
  it('passport values carry their effective date', () => {
    const c = describeCell('RATED_POWER_MVA', { value: 63, source: 'protocol', quality: 'valid', stale: false, effectiveFrom: '2026-07-01T00:00:00Z' }, MODEL_TO);
    expect(c.details.slice(0, 2)).toEqual(['По протоколу', 'Действует с 01.07.2026']);
  });
});

describe('ALM-01 · status cell', () => {
  const snap = fixtureSnapshot(['TOP_OIL']);
  const st = (code: string, available = true) => statusOf(snap.rows.find((r) => r.equipmentId === code)!, available, MODEL_TO);
  it('shows the highest active level, «Квитировано», «В норме»', () => {
    expect(st('TSN-1')).toMatchObject({ kind: 'level', text: 'Уровень 3' });
    expect(st('TSN-5')).toMatchObject({ kind: 'acknowledged', text: 'Квитировано' });
    expect(st('TSN-2')).toMatchObject({ kind: 'normal', text: 'В норме' });
  });
  it('a stale or disconnected source never implies «В норме»; unknown takes precedence', () => {
    expect(st('TSN-7').text).toBe('Нет свежих данных');
    expect(st('TSN-1', false).kind).toBe('unknown');
    expect(statusOf(row('TSN-1', 'TOP_OIL', val(1), { lastSampleTs: '2026-07-10T08:59:00Z' }), true, null).kind).toBe('nodata');
  });
});

describe('live merge by source timestamp', () => {
  it('applies newer values immediately and ignores older ones', () => {
    const snap = fixtureSnapshot(['TOP_OIL', 'THETA_H']);
    const newer = applyLive(snap, 'TSN-1', { type: 'telemetry', parameterCode: 'TOP_OIL', value: 72.1, ts: '2026-07-10T09:00:00Z' });
    expect(newer.rows[0].values.TOP_OIL?.value).toBe(72.1);
    expect(applyLive(newer, 'TSN-1', { type: 'telemetry', parameterCode: 'TOP_OIL', value: 10, ts: '2026-07-10T08:00:00Z' })).toBe(newer);
    const th = applyLive(snap, 'TSN-1', { type: 'thermal', thetaH: 97.5, ts: '2026-07-10T09:00:00Z' });
    expect(th.rows[0].values.THETA_H?.value).toBe(97.5);
    expect(applyLive(snap, 'TSN-1', { type: 'telemetry', parameterCode: 'I_HV', value: 1, ts: '2026-07-10T09:00:00Z' })).toBe(snap);
  });
});

describe('miniature data', () => {
  const pts = (vals: (number | null)[], quality: string[] = []): SeriesDto => ({
    windowId: 'A', key: 'TOP_OIL', points: vals.map((v, i) => ({
      ts: new Date(Date.parse('2026-07-10T03:00:00Z') + i * 3600_000).toISOString().replace('.000Z', 'Z'),
      to: new Date(Date.parse('2026-07-10T04:00:00Z') + i * 3600_000).toISOString().replace('.000Z', 'Z'),
      value: v, quality: quality[i] ?? (v === null ? 'missing' : 'valid'),
    })),
  });
  const range = { from: '2026-07-10T03:00:00Z', to: MODEL_TO };
  it('resting value is the last valid value in its interval; «—» when empty', () => {
    expect(restingValue('TOP_OIL', pts([60, 61, null]))).toMatchObject({ text: '61,0\u00a0°C', at: '2026-07-10T04:00:00Z', gapAtEnd: true });
    expect(restingValue('TOP_OIL', pts([null, null]))).toMatchObject({ text: '—' });
    expect(restingValue('TOP_OIL', undefined).text).toBe('—');
  });
  it('gaps break the path; isolated samples are markers; partial last bucket is hollow', () => {
    const g = sparkGeometry('TOP_OIL', pts([60, 61, null, 62, null, 63, 64], ['valid', 'valid', 'missing', 'valid', 'missing', 'valid', 'partial']), range, 120, 24);
    expect(g.paths).toHaveLength(2);
    expect(g.dots).toHaveLength(1);
    expect(g.last?.hollow).toBe(true);
    const bars = sparkGeometry('EVENT_COUNT', { ...pts([0, 2, null, 1]), key: 'EVENT_COUNT' }, range, 120, 24);
    expect(bars.bars).toHaveLength(3);
    expect(bars.paths).toHaveLength(0);
  });
  it('batches all visible plots into one window', () => {
    const w = overviewRequest(['TOP_OIL', 'E'], range);
    expect(w).toEqual([{ id: 'A', keys: ['TOP_OIL', 'E'], from: range.from, to: range.to, maxPoints: 240 }]);
  });
});

describe('SEL-01 · parameter search', () => {
  const hits = (q: string) => SIGNAL_KEYS.filter((k) => matchesSignal(k, q));
  it('finds by Russian title, code and alias, ignoring case and whitespace', () => {
    expect(hits('  масло ')).toEqual(['TOP_OIL', 'THETA_O_CALC']);
    expect(hits('TOP_OIL')).toEqual(['TOP_OIL']);
    expect(hits('рпн')).toEqual(['TAP_POS']);
    expect(hits('K')).toEqual(['K']);
    expect(hits('ресурс')).toEqual(['REMAINING_LIFE', 'REMAINING_LIFE_PCT']);
  });
});
