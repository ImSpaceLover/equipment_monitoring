// One comparator over the complete fleet snapshot (TAB-01/02). Unrounded canonical values, quality groups
// (current → stale → invalid/missing) kept in both directions, status ranking, natural code tie-break.
import { ColumnKey, columnHeader, isColumnKey } from './registry';
import { qualityGroup, statusRank } from './quality';
import type { SnapshotRow } from './types';

export type SortField = 'equipment' | 'status' | ColumnKey;
export type SortDirection = 'asc' | 'desc';
export interface SortKey { key: SortField; direction: SortDirection }

export const MAX_SORT_KEYS = 2;

export const isSortField = (k: unknown): k is SortField => k === 'equipment' || k === 'status' || isColumnKey(k);
export const sortFieldLabel = (k: SortField) => (k === 'equipment' ? 'Оборудование' : k === 'status' ? 'Состояние' : columnHeader(k));
export const directionLabel = (k: SortField, d: SortDirection) =>
  k === 'equipment' ? (d === 'asc' ? 'по возрастанию номера' : 'по убыванию номера')
    : k === 'status' ? (d === 'desc' ? 'сначала тревожные' : 'сначала в норме')
      : d === 'desc' ? 'по убыванию' : 'по возрастанию';

/** Natural order of codes: TSN-2 < TSN-10 < TSN-10A. */
export function naturalCompare(a: string, b: string): number {
  const re = /(\d+)|(\D+)/g;
  const pa = a.match(re) ?? [];
  const pb = b.match(re) ?? [];
  for (let i = 0; i < Math.min(pa.length, pb.length); i++) {
    const x = pa[i];
    const y = pb[i];
    const nx = /^\d/.test(x);
    const ny = /^\d/.test(y);
    if (nx && ny) {
      const d = Number(x) - Number(y);
      if (d !== 0) return d < 0 ? -1 : 1;
      if (x.length !== y.length) return x.length - y.length;
    } else if (x !== y) {
      const c = x.toLowerCase().localeCompare(y.toLowerCase(), 'ru');
      if (c !== 0) return c;
      return x < y ? -1 : 1;
    }
  }
  return pa.length - pb.length;
}

export interface CompareContext { warningsAvailable: boolean }

function numeric(v: number | boolean | null | undefined): number | null {
  if (typeof v === 'boolean') return v ? 1 : 0;
  return typeof v === 'number' && Number.isFinite(v) ? v : null;
}

/** Compare by one key; 0 means «tie, pass to the next key». */
export function compareByKey(a: SnapshotRow, b: SnapshotRow, k: SortKey, ctx: CompareContext): number {
  const dir = k.direction === 'asc' ? 1 : -1;
  if (k.key === 'equipment') return dir * naturalCompare(a.equipmentId, b.equipmentId);
  if (k.key === 'status') {
    const ra = statusRank(a, ctx.warningsAvailable);
    const rb = statusRank(b, ctx.warningsAvailable);
    if (ra === null || rb === null) return ra === rb ? 0 : ra === null ? 1 : -1; // unknown always last
    return ra === rb ? 0 : dir * (ra < rb ? -1 : 1);
  }
  const va = a.values[k.key];
  const vb = b.values[k.key];
  const ga = qualityGroup(va);
  const gb = qualityGroup(vb);
  if (ga !== gb) return ga - gb; // groups keep their order in both directions
  if (ga === 2) return 0; // missing ties pass to the next key
  const na = numeric(va?.value);
  const nb = numeric(vb?.value);
  if (na === null || nb === null) return 0;
  return na === nb ? 0 : dir * (na < nb ? -1 : 1);
}

export function compareRows(a: SnapshotRow, b: SnapshotRow, keys: SortKey[], ctx: CompareContext): number {
  for (const k of keys) {
    const c = compareByKey(a, b, k, ctx);
    if (c !== 0) return c;
  }
  return naturalCompare(a.equipmentId, b.equipmentId);
}

export function sortRows(rows: SnapshotRow[], keys: SortKey[], ctx: CompareContext): SnapshotRow[] {
  return [...rows].sort((a, b) => compareRows(a, b, keys, ctx));
}

/** First direction of a header: equipment ascends, everything else descends. */
export const firstDirection = (k: SortField): SortDirection => (k === 'equipment' ? 'asc' : 'desc');

/** desc → asc → off (equipment asc → desc → off). */
export function cycleDirection(k: SortField, current: SortDirection | undefined): SortDirection | null {
  const first = firstDirection(k);
  if (!current) return first;
  if (current === first) return first === 'asc' ? 'desc' : 'asc';
  return null;
}

export interface SortClickResult { keys: SortKey[]; overflow: boolean }

/** Header click. Plain click replaces previous keys; Shift adds or cycles a second key. */
export function clickSort(keys: SortKey[], field: SortField, additive: boolean): SortClickResult {
  const existing = keys.find((k) => k.key === field);
  const next = cycleDirection(field, existing?.direction);
  if (!additive) {
    // a plain click cycles the clicked key and drops every other key
    return { keys: next ? [{ key: field, direction: next }] : [], overflow: false };
  }
  if (existing) {
    return {
      keys: next ? keys.map((k) => (k.key === field ? { key: field, direction: next } : k)) : keys.filter((k) => k.key !== field),
      overflow: false,
    };
  }
  if (keys.length >= MAX_SORT_KEYS) return { keys, overflow: true };
  return { keys: [...keys, { key: field, direction: firstDirection(field) }], overflow: false };
}

/** Keep only valid, distinct keys of fields that are currently shown; at most two. */
export function sanitizeSort(keys: unknown, visible: readonly ColumnKey[]): SortKey[] {
  if (!Array.isArray(keys)) return [];
  const out: SortKey[] = [];
  for (const raw of keys) {
    if (!raw || typeof raw !== 'object') continue;
    const { key, direction } = raw as { key?: unknown; direction?: unknown };
    if (!isSortField(key) || (direction !== 'asc' && direction !== 'desc')) continue;
    if (key !== 'equipment' && key !== 'status' && !visible.includes(key)) continue;
    if (out.some((k) => k.key === key)) continue;
    out.push({ key, direction });
    if (out.length === MAX_SORT_KEYS) break;
  }
  return out;
}

/** Remove the sort keys of hidden columns; the secondary key is promoted automatically. */
export function dropHiddenSortKeys(keys: SortKey[], visible: readonly ColumnKey[]): { keys: SortKey[]; removed: SortKey[] } {
  const removed = keys.filter((k) => k.key !== 'equipment' && k.key !== 'status' && !visible.includes(k.key));
  return { keys: keys.filter((k) => !removed.includes(k)), removed };
}

/** Accessible description: «Сортировка: Масло по убыванию, затем Оборудование по возрастанию номера». */
export function describeSort(keys: SortKey[]): string {
  if (!keys.length) return 'Сортировка по номеру оборудования';
  return 'Сортировка: ' + keys.map((k) => `${sortFieldLabel(k.key)} ${directionLabel(k.key, k.direction)}`).join(', затем ');
}
