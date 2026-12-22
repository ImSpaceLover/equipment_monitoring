// Wire types of the Cobalt monitor API (frozen contract: /api/diagnostics/monitor/**).
// All instants are UTC ISO-8601 with `Z`; all ranges are half-open [from, to).
import type { Warning } from '../../../api/endpoints';

export type SourceKind = 'asutp' | 'thermal' | 'ml' | 'derived' | 'manual' | 'passport' | 'protocol' | 'unknown';
export type Quality = 'valid' | 'partial' | 'restored' | 'invalid' | 'missing' | 'warming_up' | 'unavailable';
export type ReasonCode =
  | 'no_coverage' | 'no_measurement' | 'invalid_measurement' | 'stale' | 'not_computed' | 'no_rated_current'
  | 'no_event_coverage' | 'ml_not_published' | 'ml_mixed_versions' | 'no_data' | 'unavailable';

/** One live value of the snapshot. `value` is numeric, boolean (FANS_ON) or null. */
export interface MonitorValue {
  value: number | boolean | null;
  ts?: string | null;
  /** exclusive end of an interval reading (ML hour, event hour) */
  to?: string | null;
  source?: SourceKind | string;
  /** substituted source, e.g. THETA_O_CALC shown in place of a missing TOP_OIL measurement */
  sourceKey?: string | null;
  quality?: Quality | string;
  stale?: boolean;
  reason?: ReasonCode | string | null;
  effectiveFrom?: string | null;
  modelVersion?: string | null;
}

export interface SnapshotRow {
  equipmentId: string;
  name?: string | null;
  location?: string | null;
  /** null when warnings are unavailable */
  activeCount: number | null;
  acknowledgedCount: number | null;
  maxActiveLevel: number | null;
  lastSampleTs?: string | null;
  values: Record<string, MonitorValue | undefined>;
}

export interface Snapshot {
  revision: string;
  serverTime?: string | null;
  modelTo: string | null;
  total: number;
  warningsAvailable: boolean;
  eventHour?: { from: string; to: string } | null;
  rows: SnapshotRow[];
}

export interface MlEvidence {
  hour?: string | null;
  modelVersion?: string | null;
  measured?: number | null;
  predicted?: number | null;
  E?: number | null;
  fit?: number | null;
  level?: number | null;
  exceedCount?: number | null;
  windowSize?: number | null;
  windowContinuous?: boolean | null;
}

/** Existing WarningDto plus the optional evidence link added by the backend. */
export interface MonitorWarning extends Warning {
  evidenceHour?: string | null;
  evidenceModelVersion?: string | null;
}

export interface EquipmentContext {
  equipmentId: string;
  name?: string | null;
  location?: string | null;
  ratedPower?: { value: number | null; unit?: string; source?: SourceKind | string; effectiveFrom?: string | null } | null;
  modelTo: string | null;
  lastSampleTs?: string | null;
  extents?: Record<string, { from: string; to: string } | null>;
  cadenceSeconds?: Record<string, number>;
  warningsAvailable: boolean;
  activeCount: number | null;
  acknowledgedCount: number | null;
  warnings: MonitorWarning[];
  evidence?: Record<string, MlEvidence | undefined>;
  nextCursor?: string | null;
}

export interface SeriesWindowRequest {
  id: string;
  keys: string[];
  from: string;
  to: string;
  stepSeconds?: number;
  maxPoints?: number;
  compareTo?: string;
}

export interface SeriesPointDto {
  ts: string;
  to: string;
  value: number | null;
  min?: number | null;
  max?: number | null;
  quality: Quality | string;
  valid?: number;
  expected?: number;
  invalid?: number;
  restored?: number;
  restoredValue?: number | null;
  changeCount?: number | null;
  modelVersion?: string | null;
  mixedVersions?: boolean;
  fit?: number | null;
  measured?: number | null;
  predicted?: number | null;
  E?: number | null;
  level?: number | null;
  exceedCount?: number | null;
  windowSize?: number | null;
  windowContinuous?: boolean | null;
  provenance?: string | null;
  derived?: boolean;
  /** ML partial edge hour of a window that is not hour-aligned: no value is reported */
  edge?: boolean;
  reason?: ReasonCode | string | null;
}

export interface SeriesDto {
  windowId: string;
  key: string;
  unit?: string;
  source?: SourceKind | string;
  stat?: 'mean' | 'last' | 'max' | 'count' | string;
  stepSeconds?: number;
  from?: string;
  to?: string;
  points: SeriesPointDto[];
  reason?: ReasonCode | string | null;
}

export interface SeriesError {
  windowId: string;
  key: string;
  code: string;
  retryable?: boolean;
}

/** Error body of the monitor API (400/422/429/503). */
export interface MonitorErrorBody {
  code?: string;
  message?: string;
  field?: string | null;
  correlationId?: string | null;
}

export interface SeriesResponse {
  equipmentId: string;
  series: SeriesDto[];
  errors?: SeriesError[];
}
