import { describe, expect, it } from 'vitest';
import { ApiError } from '../../../../api/client';
import { ackReducer, AckTarget, canAcknowledge, classifyAckError, evidenceText, initialAck, orderWarnings } from '../warnings';
import { fixtureWarnings, FIXTURES } from '../__fixtures__';
import type { MonitorWarning } from '../types';

const ml = (o: Partial<MonitorWarning>): MonitorWarning => ({ id: 1, equipmentId: 'TSN-1', source: 'ml', ruleCode: 'ML_RESIDUAL_LEVEL', status: 'active', level: 3, ...o });

describe('ALM-02 · ordering', () => {
  it('orders active by level desc, raise time desc, then ID; acknowledged after', () => {
    const list = [
      ml({ id: 5, level: 2, raisedAt: '2026-07-10T08:00:00Z' }),
      ml({ id: 4, level: 3, raisedAt: '2026-07-10T07:00:00Z' }),
      ml({ id: 3, level: 3, raisedAt: '2026-07-10T08:00:00Z' }),
      ml({ id: 2, level: 3, raisedAt: '2026-07-10T08:00:00Z' }),
      ml({ id: 1, level: 4, raisedAt: '2026-07-10T01:00:00Z', status: 'acknowledged' }),
    ];
    expect(orderWarnings(list).map((w) => w.id)).toEqual([2, 3, 4, 5, 1]);
    expect(orderWarnings(fixtureWarnings().filter((w) => w.equipmentId === 'TSN-1')).map((w) => w.id)).toEqual([17, 18]);
  });
});

describe('T13 · evidence sentence', () => {
  it('six consecutive hours → «в течение 4 из последних 6 часов»', () => {
    const t = evidenceText(ml({ evidenceHour: '2026-07-10T08:00:00Z' }), FIXTURES.evidence['17']);
    expect(t.title).toBe('Температура масла на 1,42 °C выше прогноза ML');
    expect(t.interval).toBe('11:00–12:00 МСК');
    expect(t.threshold).toBe('Порог 0,79 °C превышен в течение 4 из последних 6 часов');
    expect(t.coverage).toBeUndefined();
  });
  it('partial five-observation window is labelled, no false six-hour count', () => {
    const t = evidenceText(ml({}), FIXTURES.evidence['21']);
    expect(t.threshold).toBe('Порог 0,79 °C превышен в 4 из 5 наблюдений');
  });
  it('window with gaps says so; negative E reads «ниже прогноза» with the absolute magnitude', () => {
    const t = evidenceText(ml({}), FIXTURES.evidence['22']);
    expect(t.title).toBe('Температура масла на 0,86 °C ниже прогноза ML');
    expect(t.threshold).toBe('Порог 0,79 °C превышен в 1 из 6 наблюдений');
    expect(t.coverage).toBe('Окно с пропусками · по последним наблюдениям');
  });
  it('a missing count stays unknown; an extreme level-4 error with one exceedance is not inflated', () => {
    expect(evidenceText(ml({}), { E: 4.1, fit: 0.79, level: 4 }).coverage).toBe('Число превышений не записано');
    expect(evidenceText(ml({ level: 4 }), { E: 4.1, fit: 0.79, level: 4, exceedCount: 1, windowSize: 6, windowContinuous: true }).threshold)
      .toBe('Порог 0,79 °C превышен в течение 1 из последних 6 часов');
  });
  it('never copies evidence of another hour into an older warning', () => {
    const t = evidenceText(ml({ evidenceHour: '2026-07-10T05:00:00Z' }), FIXTURES.evidence['17']);
    expect(t).toEqual({ title: 'Отклонение температуры масла от прогноза ML' });
  });
  it('rule warnings show value and setpoint', () => {
    expect(evidenceText({ id: 9, source: 'rule', ruleCode: 'THETA_H', parameterName: 'Температура наиболее нагретой точки', value: 96.2, setpoint: 95 }, null).title)
      .toBe('Температура наиболее нагретой точки: 96,2 °C при уставке 95,0 °C');
  });
});

describe('ALM-03 · acknowledgement state machine', () => {
  const target: AckTarget = { id: 17, equipmentId: 'TSN-1', level: 3 };
  it('live view sends at once; historical view asks first; cancel discards', () => {
    expect(ackReducer(initialAck(), { type: 'request', target, historical: false }).entries[17].phase).toBe('pending');
    const c = ackReducer(initialAck(), { type: 'request', target, historical: true });
    expect(c.entries[17].phase).toBe('confirm');
    expect(ackReducer(c, { type: 'cancel', id: 17 }).entries[17]).toBeUndefined();
    expect(ackReducer(c, { type: 'confirm', id: 17 }).entries[17].phase).toBe('pending');
  });
  it('success records the server author and time; a duplicate request while pending is ignored', () => {
    const p = ackReducer(initialAck(), { type: 'request', target, historical: false });
    expect(ackReducer(p, { type: 'request', target, historical: false })).toBe(p);
    const d = ackReducer(p, { type: 'success', id: 17, warning: { id: 17, ackUser: 'engineer', ackAt: '2026-07-10T09:00:05Z' } });
    expect(d.entries[17]).toMatchObject({ phase: 'done', ackUser: 'engineer' });
  });
  it('409 → conflict (no automatic retry); timeout → reconcile before retry; 403 → action removed', () => {
    const p = ackReducer(initialAck(), { type: 'request', target, historical: false });
    expect(ackReducer(p, { type: 'failure', id: 17, kind: classifyAckError(new ApiError(409, 'x')) }).entries[17].phase).toBe('conflict');
    const r = ackReducer(p, { type: 'failure', id: 17, kind: classifyAckError(new DOMException('t', 'AbortError')) });
    expect(r.entries[17].phase).toBe('reconciling');
    expect(ackReducer(r, { type: 'request', target, historical: false })).toBe(r);
    expect(ackReducer(r, { type: 'reconciled', id: 17 }).entries[17].phase).toBe('timeout');
    const f = ackReducer(p, { type: 'failure', id: 17, kind: classifyAckError(new ApiError(403, 'x')) });
    expect(f.canAck).toBe(false);
    expect(canAcknowledge(ml({ id: 17 }), true, f)).toBe(false);
    expect(ackReducer(f, { type: 'request', target, historical: false })).toBe(f);
    expect(classifyAckError(new ApiError(500, 'x'))).toBe('error');
  });
  it('unknown warning state disables acknowledgement', () => {
    expect(canAcknowledge(ml({ id: 17 }), false, initialAck())).toBe(false);
    expect(canAcknowledge(ml({ id: 17, status: 'acknowledged' }), true, initialAck())).toBe(false);
    expect(canAcknowledge(ml({ id: 17 }), true, initialAck())).toBe(true);
  });
});
