// T16 / ENG-01: a late response for a previous TSN never repaints the new one; «Повторить» re-requests only the failed series.
import { act, renderHook, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { SeriesResponse, SeriesWindowRequest } from '../types';

const calls: { id: string; windows: SeriesWindowRequest[]; resolve: (r: SeriesResponse) => void }[] = [];
vi.mock('../api', async (orig) => {
  const real = await orig<typeof import('../api')>();
  return {
    ...real,
    monitorApi: {
      ...real.monitorApi,
      series: (id: string, windows: SeriesWindowRequest[]) => new Promise<SeriesResponse>((resolve) => calls.push({ id, windows, resolve })),
    },
  };
});
// eslint-disable-next-line import/first
import { useSeries } from '../hooks';

const W: SeriesWindowRequest[] = [{ id: 'A', keys: ['TOP_OIL', 'K'], from: '2026-07-10T03:00:00Z', to: '2026-07-10T09:00:00Z', maxPoints: 240 }];
const series = (eq: string, key: string, unit: string, value: number) => ({
  windowId: 'A', key, unit, source: 'asutp', stat: 'mean', stepSeconds: 60, from: W[0].from, to: W[0].to, reason: null,
  points: [{ ts: W[0].from, to: '2026-07-10T03:01:00Z', value, quality: 'valid' as const }], eq,
});
const response = (eq: string, value: number, failK = false): SeriesResponse => ({
  equipmentId: eq,
  series: [series(eq, 'TOP_OIL', 'degC', value), ...(failK ? [] : [series(eq, 'K', '', 0.8)])],
  errors: failK ? [{ windowId: 'A', key: 'K', code: 'data_unavailable', retryable: true }] : [],
} as unknown as SeriesResponse);

afterEach(() => { calls.length = 0; });

describe('useSeries', () => {
  it('drops a delayed response of the previous TSN (no stale repaint)', async () => {
    const { result, rerender } = renderHook(({ eq }) => useSeries(eq, W, { live: false, userId: 'engineer' }), { initialProps: { eq: 'TSN-1' } });
    await waitFor(() => expect(calls).toHaveLength(1));
    rerender({ eq: 'TSN-2' });
    await waitFor(() => expect(calls).toHaveLength(2));
    await act(async () => { calls[1].resolve(response('TSN-2', 64.2)); });
    await act(async () => { calls[0].resolve(response('TSN-1', 71.4)); });
    expect(result.current.data?.equipmentId).toBe('TSN-2');
    expect(result.current.data?.series[0].points[0].value).toBe(64.2);
  });
  it('retries only the failed series and merges it without touching the others', async () => {
    const { result } = renderHook(() => useSeries('TSN-1', W, { live: false, userId: 'engineer' }));
    await waitFor(() => expect(calls).toHaveLength(1));
    await act(async () => { calls[0].resolve(response('TSN-1', 71.4, true)); });
    expect(result.current.data?.errors).toHaveLength(1);
    act(() => { void result.current.retry([{ windowId: 'A', key: 'K' }]); });
    await waitFor(() => expect(calls).toHaveLength(2));
    expect(calls[1].windows.map((w) => [w.id, w.keys])).toEqual([['A', ['K']]]);
    await act(async () => {
      calls[1].resolve({ equipmentId: 'TSN-1', series: [series('TSN-1', 'K', '', 0.82)], errors: [] } as unknown as SeriesResponse);
    });
    expect(result.current.data?.errors).toEqual([]);
    expect(result.current.data?.series.map((s) => s.key).sort()).toEqual(['K', 'TOP_OIL']);
    expect(result.current.data?.series.find((s) => s.key === 'TOP_OIL')?.points[0].value).toBe(71.4);
  });
});
