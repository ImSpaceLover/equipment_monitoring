// Typed client of the three monitor endpoints plus acknowledgement through the existing warning endpoint.
// Every call takes an AbortSignal; `latest()` adds a generation counter so a stale response never commits.
import { api, isAbortError } from '../../../api/client';
import type { ColumnKey } from './registry';
import type { EquipmentContext, MonitorWarning, SeriesResponse, SeriesWindowRequest, Snapshot } from './types';

const enc = encodeURIComponent;

export const monitorApi = {
  snapshot: (fields: readonly ColumnKey[], signal?: AbortSignal) =>
    api.get<Snapshot>('/diagnostics/monitor/snapshot', { fields: fields.join(',') }, { silent: true, signal }),
  context: (equipmentId: string, signal?: AbortSignal, q: { limit?: number; cursor?: string } = {}) =>
    api.get<EquipmentContext>(`/diagnostics/monitor/${enc(equipmentId)}/context`, { limit: q.limit ?? 100, cursor: q.cursor }, { silent: true, signal }),
  series: (equipmentId: string, windows: SeriesWindowRequest[], signal?: AbortSignal) =>
    api.post<SeriesResponse>(`/diagnostics/monitor/${enc(equipmentId)}/series`, { windows }, { silent: true, signal }),
  /** POST /api/diagnostics/warnings/{id}/ack?expectedLevel=… — rejects with AbortError after `timeoutMs`. */
  ack: async (id: number, expectedLevel: number, timeoutMs = 10_000) => {
    const ctl = new AbortController();
    const timer = setTimeout(() => ctl.abort(), timeoutMs);
    try {
      return await api.post<MonitorWarning>(`/diagnostics/warnings/${id}/ack`, {}, { query: { expectedLevel }, silent: true, signal: ctl.signal });
    } finally {
      clearTimeout(timer);
    }
  },
};

/**
 * Keeps only the newest request of a kind: starting one aborts the previous; `commit` is ignored for any
 * response that is no longer the latest generation.
 */
export function latest() {
  let gen = 0;
  let ctl: AbortController | null = null;
  return {
    start() {
      ctl?.abort();
      ctl = new AbortController();
      const my = ++gen;
      return { signal: ctl.signal, isCurrent: () => my === gen, generation: my };
    },
    cancel() {
      ctl?.abort();
      ctl = null;
      gen++;
    },
    get generation() {
      return gen;
    },
  };
}

export { isAbortError };
