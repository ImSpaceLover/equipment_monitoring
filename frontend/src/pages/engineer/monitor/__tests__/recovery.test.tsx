// ENG-03 / TAB-04 recovery states and CMP-02 limit guides.
import { fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { fitGuide, recordedFit } from '../compare';
import { connectionState } from '../connection';
import { statusOf } from '../quality';
import { initialAck } from '../warnings';
import FleetTable from '../components/FleetTable';
import WarningStrip from '../components/WarningStrip';
import { fixtureContext, fixtureSnapshot, MODEL_TO } from '../__fixtures__';
import { DEFAULT_COLUMNS } from '../registry';
import type { SeriesPointDto } from '../types';

describe('connection state', () => {
  const st = (stompUp: boolean, httpFailed: boolean, hasData = true, reconciling = false) => connectionState({ stompUp, httpFailed, hasData, reconciling });
  it('«Обновление по запросу» while HTTP polling works without the socket; «Нет связи» when both fail', () => {
    expect(st(true, false)).toBe('live');
    expect(st(false, false)).toBe('polling');
    expect(st(false, true)).toBe('offline');
    expect(st(false, true, false)).toBe('offline');
    expect(st(true, true)).toBe('degraded');
  });
  it('is not current until a reconnect has been reconciled', () => {
    expect(st(true, false, true, true)).toBe('reconciling');
    expect(st(true, false, false)).toBe('connecting');
  });
});

describe('TAB-04 · status never implies «В норме» without a current response', () => {
  const snap = fixtureSnapshot(DEFAULT_COLUMNS);
  const quiet = snap.rows.find((r) => statusOf(r, true, MODEL_TO).kind === 'normal')!;
  const alarmed = snap.rows.find((r) => (r.activeCount ?? 0) > 0)!;
  it('a quiet unit reads «Нет связи»; a known level stays visible', () => {
    expect(statusOf(quiet, true, MODEL_TO, true)).toMatchObject({ kind: 'nodata', text: 'Нет связи' });
    expect(statusOf(alarmed, true, MODEL_TO, true).kind).toBe('level');
    expect(statusOf(quiet, false, MODEL_TO, true).text).toBe('Неизвестно');
  });
  it('the table shows skeleton rows for the page size on first load, then «Нет доступных ТСН» for an empty fleet', () => {
    const props = { columns: DEFAULT_COLUMNS, sort: [], selected: null, modelTo: MODEL_TO, warningsAvailable: true, onSort: vi.fn(), onSelect: vi.fn(), onHoldChange: vi.fn() };
    const { container, rerender } = render(<FleetTable {...props} rows={[]} loading skeletonRows={12} empty="Нет доступных ТСН" />);
    expect(container.querySelectorAll('tbody tr[aria-hidden=true]')).toHaveLength(12);
    expect(container.textContent).not.toContain('В норме');
    rerender(<FleetTable {...props} rows={[]} loading={false} empty="Нет доступных ТСН" />);
    expect(screen.getByText('Нет доступных ТСН')).toBeTruthy();
    rerender(<FleetTable {...props} rows={snap.rows} loading={false} disconnected />);
    expect(container.textContent).not.toContain('В норме');
  });
});

describe('warnings unavailable', () => {
  it('shows unknown state, keeps the last known warnings as stale and offers no acknowledgement', () => {
    const known = fixtureContext('TSN-1');
    const ctx = { ...known, warningsAvailable: false, warnings: [], activeCount: null, acknowledgedCount: null };
    render(<WarningStrip equipmentId="TSN-1" context={ctx} unknown loading={false} historical={false} ack={initialAck()}
      lastKnown={{ equipmentId: 'TSN-1', warnings: known.warnings, evidence: known.evidence, asOf: MODEL_TO }}
      onAck={vi.fn()} onConfirm={vi.fn()} onCancel={vi.fn()} onDismiss={vi.fn()} onOpenEventPeriod={vi.fn()} onRetry={vi.fn()} />);
    expect(screen.getByTestId('warning-strip').textContent).toContain('Состояние предупреждений неизвестно');
    const active = known.warnings.filter((w) => w.status === 'active').length;
    expect(screen.getByTestId('stale-warnings').textContent).toContain(`Последние известные: ${active} активных на 10.07.2026 12:00 МСК · устарело`);
    fireEvent.click(screen.getByRole('button', { name: /Показать/ }));
    expect(screen.getAllByText(/Устарело/).length).toBeGreaterThan(0);
    expect(screen.queryByRole('button', { name: /Квитировать/ })).toBeNull();
  });
});

describe('CMP-02 · ±FIT guides from the FIT recorded per hour', () => {
  const hour = (h: number, extra: Partial<SeriesPointDto> = {}): SeriesPointDto => ({
    ts: `2026-07-10T0${h}:00:00Z`, to: `2026-07-10T0${h + 1}:00:00Z`, value: 0.4, quality: 'valid', ...extra,
  } as SeriesPointDto);
  it('uses each hour’s own FIT and leaves hours without one empty', () => {
    const pts = [hour(1, { fit: 0.85 }), hour(2), hour(3, { fit: 0.79 }), hour(4, { fit: 0.79, mixedVersions: true }), hour(5, { fit: null })];
    expect(pts.map(recordedFit)).toEqual([0.85, null, 0.79, null, null]);
    expect(fitGuide(pts)).toEqual({ known: 2, unknown: 3, min: 0.79, max: 0.85 });
  });
  it('never draws a guide for aggregated or partial buckets', () => {
    expect(recordedFit({ ts: '2026-07-10T00:00:00Z', to: '2026-07-10T02:00:00Z', value: 1, quality: 'valid', fit: 0.79 } as SeriesPointDto)).toBeNull();
    expect(recordedFit(hour(1, { fit: 0.79, edge: true }))).toBeNull();
  });
});
