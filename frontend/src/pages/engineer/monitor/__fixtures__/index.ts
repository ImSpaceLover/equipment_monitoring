// Deterministic test fixtures (test-only; never imported by production code).
// 12 TSNs, watermark 2026-07-10T09:00:00Z = 12:00 MSK, a multi-warning unit (TSN-1), equal values (TSN-4/TSN-8),
// a late feed (TSN-7), a missing hour, restored measurements, an ML version change, a passport change (TSN-4),
// an oil fallback (TSN-6) and stale 120 readings (TSN-12). The same JSON drives scripts/gui_smoke.py.
import raw from './monitor.json';
import type { ColumnKey } from '../registry';
import type { EquipmentContext, MlEvidence, MonitorValue, MonitorWarning, Snapshot, SnapshotRow } from '../types';

interface FixtureDoc {
  modelTo: string;
  serverTime: string;
  eventHour: { from: string; to: string };
  units: { equipmentId: string; name: string; location: string; lastSampleTs: string; values: Record<string, MonitorValue> }[];
  warnings: MonitorWarning[];
  evidence: Record<string, MlEvidence>;
  scenarios: Record<string, unknown>;
}

export const FIXTURES = raw as unknown as FixtureDoc;
export const MODEL_TO = FIXTURES.modelTo;

export function fixtureWarnings(): MonitorWarning[] {
  return FIXTURES.warnings.map((w) => ({ ...w }));
}

export function fixtureSnapshot(fields: ColumnKey[], opts: { warnings?: MonitorWarning[]; warningsAvailable?: boolean } = {}): Snapshot {
  const warnings = opts.warnings ?? fixtureWarnings();
  const available = opts.warningsAvailable ?? true;
  const rows: SnapshotRow[] = FIXTURES.units.map((u) => {
    const open = warnings.filter((w) => w.equipmentId === u.equipmentId && w.status !== 'reset');
    const active = open.filter((w) => w.status === 'active');
    return {
      equipmentId: u.equipmentId, name: u.name, location: u.location, lastSampleTs: u.lastSampleTs,
      activeCount: available ? active.length : null,
      acknowledgedCount: available ? open.filter((w) => w.status === 'acknowledged').length : null,
      maxActiveLevel: available ? (active.length ? Math.max(...active.map((w) => w.level ?? 0)) : null) : null,
      values: Object.fromEntries(fields.map((f) => [f, { ...u.values[f] }])),
    };
  });
  return {
    revision: 'snap-fixture', serverTime: FIXTURES.serverTime, modelTo: MODEL_TO, total: rows.length,
    warningsAvailable: available, eventHour: FIXTURES.eventHour, rows,
  };
}

export function fixtureContext(equipmentId: string, warnings = fixtureWarnings()): EquipmentContext {
  const u = FIXTURES.units.find((x) => x.equipmentId === equipmentId)!;
  const open = warnings.filter((w) => w.equipmentId === equipmentId && w.status !== 'reset');
  const rp = u.values.RATED_POWER_MVA;
  return {
    equipmentId, name: u.name, location: u.location,
    ratedPower: { value: rp.value as number, unit: 'MVA', source: rp.source, effectiveFrom: rp.effectiveFrom },
    modelTo: MODEL_TO, lastSampleTs: u.lastSampleTs, extents: {}, cadenceSeconds: {},
    warningsAvailable: true,
    activeCount: open.filter((w) => w.status === 'active').length,
    acknowledgedCount: open.filter((w) => w.status === 'acknowledged').length,
    warnings: open,
    evidence: Object.fromEntries(open.filter((w) => FIXTURES.evidence[String(w.id)]).map((w) => [String(w.id), FIXTURES.evidence[String(w.id)]])),
    nextCursor: null,
  };
}

/** A row with one value, for comparator tests. */
export function row(code: string, key: ColumnKey, value: MonitorValue | undefined, extra: Partial<SnapshotRow> = {}): SnapshotRow {
  return {
    equipmentId: code, name: code, location: '', activeCount: 0, acknowledgedCount: 0, maxActiveLevel: null,
    lastSampleTs: '2026-07-10T08:59:00Z', values: { [key]: value }, ...extra,
  };
}

export const val = (value: number | boolean | null, extra: Partial<MonitorValue> = {}): MonitorValue => ({
  value, ts: '2026-07-10T08:59:00Z', source: 'asutp', quality: value === null ? 'missing' : 'valid', stale: false, ...extra,
});
