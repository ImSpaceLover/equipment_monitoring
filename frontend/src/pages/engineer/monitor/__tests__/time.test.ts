// Time math of the investigation workspace. Runs in a non-MSK browser zone (T08: same UTC query and labels).
import { beforeAll, describe, expect, it } from 'vitest';
import { dayjs, pickerTime } from '../../../../utils/format';
import { intervalLabel, mskDateTime } from '../format';
import {
  alignToHours, boundsOf, bucketCount, centreOn, checkDurationChange, chooseStep, compareRange, mapToB, moveCursor,
  neighbourValid, offsetClock, offsetLabel, overlaps, periodFromPickers, roundOutward, shiftRange, stepChoices,
  validateCompare, validatePeriod,
} from '../time';
import { fixtureContext, MODEL_TO } from '../__fixtures__';
import type { SeriesPointDto } from '../types';

beforeAll(() => {
  (globalThis as unknown as { process: { env: Record<string, string> } }).process.env.TZ = 'America/New_York';
});

const ms = (iso: string) => Date.parse(iso);
const latest = { latest: ms(MODEL_TO) };
const bounds = { earliest: ms('2026-07-01T00:00:00Z'), latest: ms(MODEL_TO) };

describe('T08 · exact period in MSK from a browser in another zone', () => {
  it('the test really runs outside MSK', () => {
    expect(new Date(ms('2026-07-10T03:00:00Z')).getTimezoneOffset()).not.toBe(-180);
  });
  it('06:00–12:00 MSK maps to [03:00Z, 09:00Z) and labels stay MSK', () => {
    // the pickers expose MSK wall-clock fields in the browser zone
    const from = dayjs('2026-07-10T06:00:00');
    const to = dayjs('2026-07-10T12:00:00');
    const r = periodFromPickers(from, to);
    expect(new Date(r.from!).toISOString()).toBe('2026-07-10T03:00:00.000Z');
    expect(new Date(r.to!).toISOString()).toBe('2026-07-10T09:00:00.000Z');
    expect(intervalLabel(r.from, r.to)).toBe('06:00–12:00 МСК');
    expect(pickerTime('2026-07-10T03:00:00Z').format('DD.MM.YYYY HH:mm')).toBe('10.07.2026 06:00');
  });
  it('blocks reversed, too short, overlong and future requests with inline text', () => {
    const a = ms('2026-07-10T03:00:00Z');
    expect(validatePeriod(a, a + 6 * 3600_000, latest)).toBeNull();
    expect(validatePeriod(a, a - 60_000, latest)).toBe('Конец периода должен быть позже начала');
    expect(validatePeriod(a, a, latest)).toBe('Конец периода должен быть позже начала');
    expect(validatePeriod(a, a + 30_000, latest)).toBe('Период должен быть не короче 1 минуты');
    expect(validatePeriod(a - 32 * 86_400_000, a, latest)).toBe('Период должен быть не длиннее 31 суток');
    expect(validatePeriod(a - 31 * 86_400_000, a, latest)).toBeNull();
    expect(validatePeriod(a, ms('2026-07-10T09:01:00Z'), latest)).toContain('не может быть позже последних данных модели (10.07.2026 12:00 МСК)');
    expect(validatePeriod(null, a, latest)).toBe('Укажите начало и конец периода');
  });
  it('availability bounds come from the context extents, ML coverage separately; no watermark → archive end', () => {
    const ctx = fixtureContext('TSN-1');
    ctx.extents = {
      TOP_OIL: { from: '2026-07-01T00:00:00Z', to: '2026-07-10T09:00:00Z' },
      ML_PREDICTED: { from: '2026-07-02T00:00:00Z', to: '2026-07-10T09:00:00Z' },
      E: null,
    };
    expect(boundsOf(ctx, MODEL_TO)).toEqual({
      earliest: ms('2026-07-01T00:00:00Z'), latest: ms(MODEL_TO), mlFrom: ms('2026-07-02T00:00:00Z'), mlTo: ms(MODEL_TO),
    });
    expect(boundsOf({ ...ctx, modelTo: null }, null).latest).toBe(ms('2026-07-10T09:00:00Z'));
  });
});

describe('TIME-02 · navigation, centring and zoom', () => {
  const six = { from: '2026-07-10T03:00:00Z', to: '2026-07-10T09:00:00Z' };
  it('«Назад»/«Вперёд» move exactly one duration and stop at the watermark or the archive start', () => {
    expect(shiftRange(six, -1, bounds).range).toEqual({ from: '2026-07-09T21:00:00Z', to: '2026-07-10T03:00:00Z' });
    expect(shiftRange(six, 1, bounds)).toMatchObject({ range: null, atLive: true });
    expect(shiftRange({ from: '2026-07-09T21:00:00Z', to: '2026-07-10T03:00:00Z' }, 1, bounds)).toEqual({ range: six, atLive: true });
    expect(shiftRange({ from: '2026-06-30T18:00:00Z', to: '2026-07-01T00:00:00Z' }, -1, bounds).range).toBeNull();
  });
  it('«Перейти к моменту» centres the duration, bounded by the archive limits', () => {
    expect(centreOn(ms('2026-07-10T06:00:00Z'), 360, bounds)).toEqual(six);
    expect(centreOn(ms('2026-07-10T08:00:00Z'), 360, bounds)).toEqual(six);
    expect(centreOn(ms('2026-07-01T01:00:00Z'), 360, bounds)).toEqual({ from: '2026-07-01T00:00:00Z', to: '2026-07-01T06:00:00Z' });
  });
  it('zoom bounds round outward to minutes and never pass the watermark', () => {
    expect(roundOutward(ms('2026-07-10T04:10:30Z'), ms('2026-07-10T04:20:10Z'), latest.latest))
      .toEqual({ from: '2026-07-10T04:10:00Z', to: '2026-07-10T04:21:00Z' });
    expect(roundOutward(ms('2026-07-10T08:59:20Z'), ms('2026-07-10T09:30:00Z'), latest.latest))
      .toEqual({ from: '2026-07-10T08:59:00Z', to: '2026-07-10T09:00:00Z' });
  });
  it('«Выровнять по часам» widens to whole hours inside the watermark', () => {
    expect(alignToHours({ from: '2026-07-10T03:30:00Z', to: '2026-07-10T08:30:00Z' }, latest.latest))
      .toEqual({ from: '2026-07-10T03:00:00Z', to: '2026-07-10T09:00:00Z' });
    expect(alignToHours({ from: '2026-07-10T03:30:00Z', to: '2026-07-10T08:59:00Z' }, ms('2026-07-10T08:59:00Z')))
      .toEqual({ from: '2026-07-10T03:00:00Z', to: '2026-07-10T08:00:00Z' });
  });
});

describe('CMP-01 · comparison windows', () => {
  const A = { from: '2026-07-10T03:00:00Z', to: '2026-07-10T09:00:00Z' };
  it('previous period, one and seven calendar days earlier in MSK, custom start with B.to = B.from + D', () => {
    expect(compareRange(A, { preset: 'previous' })).toEqual({ from: '2026-07-09T21:00:00Z', to: '2026-07-10T03:00:00Z' });
    expect(compareRange(A, { preset: 'day' })).toEqual({ from: '2026-07-09T03:00:00Z', to: '2026-07-09T09:00:00Z' });
    expect(compareRange(A, { preset: 'week' })).toEqual({ from: '2026-07-03T03:00:00Z', to: '2026-07-03T09:00:00Z' });
    expect(compareRange(A, { preset: 'custom', customFrom: '2026-07-08T02:30:00Z' })).toEqual({ from: '2026-07-08T02:30:00Z', to: '2026-07-08T08:30:00Z' });
    // labels of B are B's own dates
    const B = compareRange(A, { preset: 'day' })!;
    expect(mskDateTime(B.from)).toBe('09.07.2026 06:00 МСК');
  });
  it('a day earlier crosses the MSK midnight correctly', () => {
    const late = { from: '2026-07-09T20:00:00Z', to: '2026-07-10T02:00:00Z' }; // 23:00 – 05:00 MSK
    expect(compareRange(late, { preset: 'day' })).toEqual({ from: '2026-07-08T20:00:00Z', to: '2026-07-09T02:00:00Z' });
  });
  it('rejects identical periods and a B in the future; flags overlap', () => {
    expect(validateCompare(A, A, latest).error).toBe('Периоды A и B совпадают. Выберите другой период B');
    const half = { from: '2026-07-10T00:00:00Z', to: '2026-07-10T06:00:00Z' };
    expect(validateCompare(A, half, latest)).toEqual({ error: null, warning: 'Периоды пересекаются' });
    expect(validateCompare(A, compareRange(A, { preset: 'previous' }), latest)).toEqual({ error: null, warning: null });
    expect(validateCompare(A, { from: '2026-07-10T04:00:00Z', to: '2026-07-10T10:00:00Z' }, latest).error).toContain('после последних данных');
    expect(overlaps(A, half)).toBe(true);
  });
  it('a custom B keeps its start on a duration change and rejects an impossible end', () => {
    const spec = { preset: 'custom' as const, customFrom: '2026-07-10T01:00:00Z' };
    expect(checkDurationChange(spec, { from: '2026-07-10T03:00:00Z', to: '2026-07-10T09:00:00Z' }, latest)).toBeNull();
    expect(checkDurationChange(spec, { from: '2026-07-09T21:00:00Z', to: '2026-07-10T09:00:00Z' }, latest)).toContain('Нельзя изменить длительность до 12 ч');
    expect(checkDurationChange({ preset: 'day' }, { from: '2026-07-09T09:00:00Z', to: '2026-07-10T09:00:00Z' }, latest)).toBeNull();
  });
  it('maps an elapsed offset of A to B and prints offsets', () => {
    const B = compareRange(A, { preset: 'day' })!;
    expect(new Date(mapToB(ms('2026-07-10T06:00:00Z'), A, B)).toISOString()).toBe('2026-07-09T06:00:00.000Z');
    expect(offsetClock(3 * 3600_000)).toBe('+03:00');
    expect(offsetClock(26.5 * 3600_000)).toBe('+1 сут 02:30');
    expect(offsetLabel(0)).toBe('+0 ч');
    expect(offsetLabel(6 * 3600_000)).toBe('+6 ч');
    expect(offsetLabel(30 * 60_000)).toBe('+30 мин');
  });
});

describe('DATA-03 · resolution', () => {
  const r = (h: number) => ({ from: '2026-07-10T03:00:00Z', to: new Date(ms('2026-07-10T03:00:00Z') + h * 3600_000).toISOString() });
  it('≤ 240 per miniature and ≤ 1 200 per expanded series, smallest supported step', () => {
    expect(chooseStep(r(6), 240)).toBe(300);
    expect(chooseStep(r(24), 240)).toBe(900);
    expect(chooseStep(r(168), 240)).toBe(3600);
    expect(chooseStep(r(6), 1200)).toBe(60);
    expect(chooseStep(r(24), 1200)).toBe(300);
    expect(chooseStep(r(31 * 24), 1200)).toBe(3600);
    expect(chooseStep(r(6), 1200, { atLeast: 300 })).toBe(300);
  });
  it('ML uses at least one hour on whole-hour boundaries, counting a partial edge hour', () => {
    expect(chooseStep(r(6), 1200, { hourly: true })).toBe(3600);
    expect(bucketCount(ms('2026-07-10T03:30:00Z'), ms('2026-07-10T09:30:00Z'), 3600, true)).toBe(7);
    expect(bucketCount(ms('2026-07-10T03:30:00Z'), ms('2026-07-10T09:30:00Z'), 3600, false)).toBe(6);
    expect(chooseStep({ from: '2026-07-10T03:30:00Z', to: '2026-07-20T03:30:00Z' }, 240, { hourly: true })).toBe(7200);
  });
  it('coarser choices only', () => {
    expect(stepChoices(r(6), 1200)).toEqual([60, 300, 900, 1800, 3600, 7200]);
  });
});

describe('TIME-04 · cursor', () => {
  const pt = (h: number, v: number | null): SeriesPointDto => ({
    ts: new Date(ms('2026-07-10T03:00:00Z') + h * 3600_000).toISOString(), to: new Date(ms('2026-07-10T03:00:00Z') + (h + 1) * 3600_000).toISOString(),
    value: v, quality: v === null ? 'missing' : 'valid',
  });
  const pts = [pt(0, 1), pt(1, null), pt(2, null), pt(3, 4), pt(4, 5)];
  it('←/→ one bucket, Home/End first/last', () => {
    expect(moveCursor(pts, null, 'Home')).toBe(ms('2026-07-10T03:00:00Z'));
    expect(moveCursor(pts, null, 'End')).toBe(ms('2026-07-10T07:00:00Z'));
    expect(moveCursor(pts, ms('2026-07-10T03:20:00Z'), 'ArrowRight')).toBe(ms('2026-07-10T04:00:00Z'));
    expect(moveCursor(pts, ms('2026-07-10T03:00:00Z'), 'ArrowLeft')).toBe(ms('2026-07-10T03:00:00Z'));
    expect(moveCursor(pts, ms('2026-07-10T07:00:00Z'), 'ArrowRight')).toBe(ms('2026-07-10T07:00:00Z'));
  });
  it('a cursor in a gap offers the previous and next valid sample', () => {
    const n = neighbourValid(pts, ms('2026-07-10T04:30:00Z'));
    expect([n.prev?.ts, n.next?.ts]).toEqual([pts[0].ts, pts[3].ts]);
  });
});
