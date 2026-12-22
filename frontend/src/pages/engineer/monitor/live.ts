// Live telemetry merge (ENG-01): immutable replacement by equipment, key and source timestamp. An older
// source timestamp never overwrites a newer live value. Values that arrive this way are measured or computed
// by the plant services; quality comes from the message (validity) when present.
import { toMs } from './format';
import type { ColumnKey } from './registry';
import type { MonitorValue, Snapshot, SnapshotRow } from './types';

export type LiveMessage = Record<string, unknown> & { type?: string };

const THERMAL_FIELDS: [string, ColumnKey][] = [
  ['thetaH', 'THETA_H'], ['thetaOCalc', 'THETA_O_CALC'], ['V', 'V'], ['L', 'L'],
  ['remainingLifeH', 'REMAINING_LIFE'], ['remainingLifePct', 'REMAINING_LIFE_PCT'], ['k', 'K'],
];
const MEASURED: ColumnKey[] = ['TOP_OIL', 'AMBIENT', 'I_HV', 'U_LV', 'TAP_POS', 'FANS_ON'];

function num(v: unknown): number | boolean | null {
  if (v === null || v === undefined || v === '') return null;
  if (typeof v === 'boolean') return v;
  const n = Number(v);
  return Number.isFinite(n) ? n : null;
}

/** Updates carried by one STOMP telemetry message, keyed by column. */
export function updatesOf(m: LiveMessage): Partial<Record<ColumnKey, MonitorValue>> {
  if (!m || typeof m !== 'object' || typeof m.ts !== 'string') return {};
  const ts = m.ts;
  const type = m.type ?? ('thetaH' in m ? 'thermal' : 'E' in m ? 'ml' : 'telemetry');
  const out: Partial<Record<ColumnKey, MonitorValue>> = {};
  if (type === 'thermal') {
    for (const [field, key] of THERMAL_FIELDS) {
      if (!(field in m)) continue;
      const value = num(m[field]);
      out[key] = { value, ts, source: key === 'K' ? 'derived' : 'thermal', quality: value === null ? 'missing' : 'valid', stale: false };
    }
    return out;
  }
  if (type === 'ml') return {}; // hourly ML values come with the snapshot (evidence must stay hour-bound)
  const code = m.parameterCode as string | undefined;
  if (!code || !MEASURED.includes(code as ColumnKey)) return {};
  const raw = num(m.value);
  const value = code === 'FANS_ON' && typeof raw === 'number' ? raw === 1 : raw;
  const invalid = m.validity && m.validity !== 'valid';
  out[code as ColumnKey] = {
    value: invalid ? null : value, ts, source: 'asutp', quality: invalid ? 'invalid' : value === null ? 'missing' : 'valid',
    stale: false, reason: invalid ? 'invalid_measurement' : null,
  };
  return out;
}

/** Apply a message to one row of the snapshot, only for requested fields and newer timestamps. */
export function applyLive(snapshot: Snapshot, equipmentId: string, m: LiveMessage): Snapshot {
  const updates = updatesOf(m);
  const keys = Object.keys(updates) as ColumnKey[];
  if (!keys.length) return snapshot;
  let changed = false;
  const rows = snapshot.rows.map((row): SnapshotRow => {
    if (row.equipmentId !== equipmentId) return row;
    const values = { ...row.values };
    for (const k of keys) {
      if (!(k in values)) continue; // not a visible column
      const cur = values[k];
      const next = updates[k]!;
      const tc = toMs(cur?.ts ?? null);
      const tn = toMs(next.ts ?? null);
      if (tc !== null && tn !== null && tn <= tc) continue;
      // keep a substituted oil value explicit: a measured message replaces it, nothing else does
      values[k] = next;
      changed = true;
    }
    if (!changed) return row;
    const lst = toMs(row.lastSampleTs ?? null);
    const t = toMs(m.ts as string);
    return { ...row, values, lastSampleTs: t !== null && (lst === null || t > lst) ? (m.ts as string) : row.lastSampleTs };
  });
  return changed ? { ...snapshot, rows } : snapshot;
}
