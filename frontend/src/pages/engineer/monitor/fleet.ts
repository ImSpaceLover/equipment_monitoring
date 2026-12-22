// Fleet derivation (TAB-01): filter all accessible rows by status and search, sort the complete result, paginate.
// Counts come from the same snapshot and stay independent of search and page.
import { eqLabel } from '../../../utils/labels';
import { compareRows, SortKey } from './sorting';
import type { StatusTab } from './state';
import type { SnapshotRow } from './types';

/** «ТСН-2», «тсн 2», «TSN2» → «tsn-2». */
export function normalizeQuery(q: string): string {
  return q.trim().toLowerCase().replace(/ё/g, 'е').replace(/тсн/g, 'tsn')
    .replace(/[\s_\u2010\u2011\u2012\u2013\u2014]+/g, '-').replace(/^tsn(?=\d)/, 'tsn-').replace(/-+/g, '-');
}

const norm = (s: string | null | undefined) => normalizeQuery(s ?? '');

/** Search over code, equipment name and location. A code query ending in a digit names that unit only. */
export function matchesSearch(row: SnapshotRow, query: string): boolean {
  const q = normalizeQuery(query);
  if (!q) return true;
  const code = norm(row.equipmentId);
  const label = norm(eqLabel(row.equipmentId));
  const codeHit = /\d$/.test(q) ? code === q || label === q || (code.startsWith(q) && !/^\d/.test(code.slice(q.length)))
    : code.includes(q) || label.includes(q);
  return codeHit || norm(row.name).includes(q) || norm(row.location).includes(q);
}

export function matchesTab(row: SnapshotRow, tab: StatusTab): boolean {
  if (tab === 'active') return (row.activeCount ?? 0) > 0;
  if (tab === 'acknowledged') return (row.acknowledgedCount ?? 0) > 0;
  return true;
}

export interface FleetCounts {
  all: number;
  /** null when the warning state is unknown */
  active: number | null;
  acknowledged: number | null;
  /** units counted in both tabs */
  overlap: number | null;
}

export function fleetCounts(rows: SnapshotRow[], warningsAvailable: boolean): FleetCounts {
  if (!warningsAvailable || rows.some((r) => r.activeCount === null || r.acknowledgedCount === null)) {
    return { all: rows.length, active: null, acknowledged: null, overlap: null };
  }
  const active = rows.filter((r) => (r.activeCount ?? 0) > 0);
  const ack = rows.filter((r) => (r.acknowledgedCount ?? 0) > 0);
  return { all: rows.length, active: active.length, acknowledged: ack.length, overlap: active.filter((r) => (r.acknowledgedCount ?? 0) > 0).length };
}

export interface FleetView {
  /** codes of the complete filtered + sorted result */
  order: string[];
  filteredCount: number;
  counts: FleetCounts;
}

export function deriveFleet(rows: SnapshotRow[], opts: {
  tab: StatusTab; search: string; sort: SortKey[]; warningsAvailable: boolean;
}): FleetView {
  const filtered = rows.filter((r) => matchesTab(r, opts.tab) && matchesSearch(r, opts.search));
  const sorted = [...filtered].sort((a, b) => compareRows(a, b, opts.sort, { warningsAvailable: opts.warningsAvailable }));
  return { order: sorted.map((r) => r.equipmentId), filteredCount: filtered.length, counts: fleetCounts(rows, opts.warningsAvailable) };
}

export interface PageSlice { codes: string[]; page: number; pageCount: number; from: number; to: number; total: number }

/** Clamp the page index (e.g. after deletions) and cut one page. */
export function paginate(order: string[], page: number, pageSize: number): PageSlice {
  const pageCount = Math.max(1, Math.ceil(order.length / pageSize));
  const p = Math.min(Math.max(0, page), pageCount - 1);
  const start = p * pageSize;
  const codes = order.slice(start, start + pageSize);
  return { codes, page: p, pageCount, from: codes.length ? start + 1 : 0, to: start + codes.length, total: order.length };
}

/** Where the selected unit is, and which filters hide it (UI-02). */
export function locateSelection(rows: SnapshotRow[], selected: string | null, opts: {
  tab: StatusTab; search: string; sort: SortKey[]; warningsAvailable: boolean; pageSize: number; page: number;
}) {
  if (!selected) return null;
  const row = rows.find((r) => r.equipmentId === selected);
  if (!row) return { present: false as const };
  const excludedByTab = !matchesTab(row, opts.tab);
  const excludedBySearch = !matchesSearch(row, opts.search);
  const tab = excludedByTab ? 'all' : opts.tab;
  const search = excludedBySearch ? '' : opts.search;
  const { order } = deriveFleet(rows, { ...opts, tab, search });
  const index = order.indexOf(selected);
  const targetPage = Math.floor(index / opts.pageSize);
  return { present: true as const, excludedByTab, excludedBySearch, targetPage };
}

/** «1–6 из 12» */
export const pageRangeLabel = (s: PageSlice) => (s.total ? `${s.from}–${s.to} из ${s.total}` : '0 из 0');
