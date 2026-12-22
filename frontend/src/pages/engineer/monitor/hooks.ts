// Request hooks of the workspace. Results are kept apart from the saved layout and UI drafts (ENG-01).
// Every request is cancellable and checked against a generation counter before it commits.
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { getStompStatus, onStompStatus } from '../../../api/stomp';
import { latest, monitorApi, isAbortError } from './api';
import type { ColumnKey } from './registry';
import { mergeSeries, requestKey, retryWindows } from './series';
import type { EquipmentContext, SeriesResponse, SeriesWindowRequest, Snapshot } from './types';

export const SNAPSHOT_INTERVAL = 15_000;
export const SERIES_COALESCE = 5_000;
export const REORDER_INTERVAL = 5_000;

export function useDocumentVisible(): boolean {
  const [visible, setVisible] = useState(() => typeof document === 'undefined' || document.visibilityState !== 'hidden');
  useEffect(() => {
    const on = () => setVisible(document.visibilityState !== 'hidden');
    document.addEventListener('visibilitychange', on);
    return () => document.removeEventListener('visibilitychange', on);
  }, []);
  return visible;
}

/** Calls `fn` whenever the STOMP connection is (re-)established. */
export function useOnReconnect(fn: () => void) {
  const ref = useRef(fn);
  ref.current = fn;
  useEffect(() => {
    let prev = getStompStatus();
    return onStompStatus((s) => {
      if (s === 'connected' && prev !== 'connected') ref.current();
      prev = s;
    });
  }, []);
}

/**
 * ENG-03 reconnect: when the socket comes back, snapshot, selected context and live trends are refreshed together;
 * `reconciling` stays true until all of them answered, so nothing is marked current from a half-updated screen.
 */
export function useReconcile(tasks: () => Promise<unknown>[]) {
  const [reconciling, setReconciling] = useState(false);
  const gen = useRef(0);
  const ref = useRef(tasks);
  ref.current = tasks;
  useOnReconnect(() => {
    const g = ++gen.current;
    setReconciling(true);
    void Promise.allSettled(ref.current()).then(() => {
      if (gen.current === g) setReconciling(false);
    });
  });
  return reconciling;
}

export class IncompleteSnapshotError extends Error {}

/** A snapshot must hold every authorized unit exactly once; partial ones are discarded. */
export function checkSnapshot(s: Snapshot | undefined | null): Snapshot {
  if (!s || !Array.isArray(s.rows)) throw new IncompleteSnapshotError('no rows');
  const ids = new Set(s.rows.map((r) => r.equipmentId));
  if (s.rows.length !== s.total || ids.size !== s.rows.length) throw new IncompleteSnapshotError('incomplete');
  return s;
}

/**
 * Live fleet snapshot: every 15 s (also while the socket is down) and on demand. Reconnects are reconciled by the
 * workspace (`useReconcile`), which refreshes snapshot, context and live trends together before marking data current.
 */
export function useSnapshot(fields: readonly ColumnKey[]) {
  const [data, setData] = useState<Snapshot | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [loading, setLoading] = useState(true);
  const [lastSuccess, setLastSuccess] = useState<number | null>(null);
  const req = useRef(latest());
  const fieldsKey = fields.join(',');
  const fieldsRef = useRef(fields);
  fieldsRef.current = fields;

  const refresh = useCallback(async (): Promise<boolean> => {
    const r = req.current.start();
    try {
      const s = checkSnapshot(await monitorApi.snapshot(fieldsRef.current, r.signal));
      if (!r.isCurrent()) return false;
      setData(s);
      setError(null);
      setLastSuccess(Date.now());
      return true;
    } catch (e) {
      if (isAbortError(e) || !r.isCurrent()) return false;
      setError(e);
      return false;
    } finally {
      if (r.isCurrent()) setLoading(false);
    }
  }, []);

  useEffect(() => {
    void refresh();
    const t = setInterval(() => void refresh(), SNAPSHOT_INTERVAL);
    const cur = req.current;
    return () => {
      clearInterval(t);
      cur.cancel();
    };
  }, [fieldsKey, refresh]);

  return { data, setData, error, loading, lastSuccess, refresh };
}

/** Last warnings known for a unit while the warning service is unavailable: shown as stale, never acknowledgeable. */
export interface KnownWarnings { equipmentId: string; warnings: EquipmentContext['warnings']; evidence: EquipmentContext['evidence']; asOf: string | null }

/**
 * Context of the selected unit (rated power, extents, open warnings with evidence). A failed refresh keeps the last
 * context (with `error` set); `lastKnown` keeps the last warnings received while warnings were available.
 */
export function useEquipmentContext(equipmentId: string | null) {
  const [data, setData] = useState<EquipmentContext | null>(null);
  const [lastKnown, setLastKnown] = useState<KnownWarnings | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [loading, setLoading] = useState(false);
  const req = useRef(latest());
  const idRef = useRef(equipmentId);
  idRef.current = equipmentId;

  const refresh = useCallback(async () => {
    const id = idRef.current;
    if (!id) return null;
    const r = req.current.start();
    setLoading(true);
    try {
      const c = await monitorApi.context(id, r.signal);
      if (!r.isCurrent() || c?.equipmentId !== idRef.current) return null;
      setData(c);
      setError(null);
      if (c.warningsAvailable) setLastKnown({ equipmentId: c.equipmentId, warnings: c.warnings, evidence: c.evidence, asOf: c.modelTo ?? null });
      return c;
    } catch (e) {
      if (isAbortError(e) || !r.isCurrent()) return null;
      setError(e);
      return null;
    } finally {
      if (r.isCurrent()) setLoading(false);
    }
  }, []);

  useEffect(() => {
    // clear the previous unit's details immediately; never show them under the new title
    setData(null);
    setError(null);
    setLastKnown(null);
    if (!equipmentId) {
      req.current.cancel();
      return;
    }
    void refresh();
    const t = setInterval(() => void refresh(), SNAPSHOT_INTERVAL);
    const cur = req.current;
    return () => {
      clearInterval(t);
      cur.cancel();
    };
  }, [equipmentId, refresh]);

  return { data, setData, error, loading, refresh, lastKnown: lastKnown?.equipmentId === equipmentId ? lastKnown : null };
}

const CACHE_LIMIT = 8;

export interface SeriesPair { windowId: string; key: string }

/**
 * Batched series of one request scope (the overview, or the expanded chart). Keyed by user, equipment, keys,
 * resolved windows, resolution and comparison; obsolete requests are aborted and a generation check keeps a stale
 * response from repainting a newer context. `invalidate()` coalesces live refreshes to one batch per 5 s and pauses
 * while the document is hidden. `retry(pairs)` re-requests only the failed series and merges them in.
 * The per-session cache is bounded and dropped on unmount (logout, other user).
 */
export function useSeries(equipmentId: string | null, windows: SeriesWindowRequest[], opts: { live: boolean; userId?: string; paused?: boolean }) {
  const key = equipmentId && windows.length && !opts.paused ? requestKey(equipmentId, windows, opts.userId) : null;
  const cache = useRef(new Map<string, SeriesResponse>());
  const [state, setState] = useState<{ key: string | null; data: SeriesResponse | null; error: unknown; loading: boolean }>(
    { key: null, data: null, error: null, loading: false });
  const [retrying, setRetrying] = useState<string[]>([]);
  const req = useRef(latest());
  const retryReq = useRef(latest());
  const lastFetch = useRef(0);
  const pendingTimer = useRef<ReturnType<typeof setTimeout>>();
  const dirty = useRef(false);
  const visible = useDocumentVisible();
  const args = useRef({ equipmentId, windows, key });
  args.current = { equipmentId, windows, key };

  const remember = (k: string, resp: SeriesResponse) => {
    cache.current.delete(k);
    cache.current.set(k, resp);
    while (cache.current.size > CACHE_LIMIT) cache.current.delete(cache.current.keys().next().value as string);
  };

  const fetchNow = useCallback(async () => {
    const { equipmentId: id, windows: w, key: k } = args.current;
    if (!id || !k) return;
    const r = req.current.start();
    retryReq.current.cancel();
    setRetrying([]);
    lastFetch.current = Date.now();
    dirty.current = false;
    setState((s) => (s.key === k ? { ...s, loading: true } : { key: k, data: cache.current.get(k) ?? null, error: null, loading: true }));
    try {
      const resp = await monitorApi.series(id, w, r.signal);
      if (!r.isCurrent() || args.current.key !== k || resp?.equipmentId !== args.current.equipmentId) return;
      remember(k, resp);
      setState({ key: k, data: resp, error: null, loading: false });
    } catch (e) {
      if (isAbortError(e) || !r.isCurrent()) return;
      setState((s) => ({ ...s, key: k, error: e, loading: false }));
    }
  }, []);

  const retry = useCallback(async (pairs: SeriesPair[]) => {
    const { equipmentId: id, windows: w, key: k } = args.current;
    if (!id || !k || !pairs.length) return;
    const sub = retryWindows(w, pairs);
    if (!sub.length) return;
    const all = sub.flatMap((x) => x.keys.map((key) => ({ windowId: x.id, key })));
    const r = retryReq.current.start();
    setRetrying(all.map((p) => `${p.windowId}:${p.key}`));
    try {
      const resp = await monitorApi.series(id, sub, r.signal);
      if (!r.isCurrent() || args.current.key !== k || resp?.equipmentId !== args.current.equipmentId) return;
      setState((s) => {
        if (s.key !== k || !s.data) return s;
        const data = mergeSeries(s.data, resp, all);
        remember(k, data);
        return { ...s, data };
      });
    } catch (e) {
      if (isAbortError(e) || !r.isCurrent()) return;
      // the series stay marked as failed; the scoped «Повторить» remains available
    } finally {
      if (r.isCurrent()) setRetrying([]);
    }
  }, []);

  useEffect(() => {
    clearTimeout(pendingTimer.current);
    pendingTimer.current = undefined;
    if (!key) {
      req.current.cancel();
      retryReq.current.cancel();
      setState({ key: null, data: null, error: null, loading: false });
      return;
    }
    void fetchNow();
  }, [key, fetchNow]);

  const invalidate = useCallback(() => {
    if (!opts.live) return; // fixed windows stay unchanged unless explicitly refreshed
    dirty.current = true;
    if (document.visibilityState === 'hidden') return;
    const wait = Math.max(0, lastFetch.current + SERIES_COALESCE - Date.now());
    if (pendingTimer.current) return;
    pendingTimer.current = setTimeout(() => {
      pendingTimer.current = undefined;
      if (dirty.current) void fetchNow();
    }, wait);
  }, [opts.live, fetchNow]);

  useEffect(() => {
    if (visible && dirty.current && opts.live) void fetchNow();
  }, [visible, opts.live, fetchNow]);

  useEffect(() => () => {
    clearTimeout(pendingTimer.current);
    req.current.cancel();
    retryReq.current.cancel();
    cache.current.clear();
  }, []);

  // a stale response must never repaint a newer context
  const current = state.key === key;
  return {
    data: current ? state.data : (key ? cache.current.get(key) ?? null : null),
    error: current ? state.error : null,
    loading: current ? state.loading : !!key,
    retrying,
    refetch: fetchNow,
    retry,
    invalidate,
  };
}

/**
 * Live reorder batching (TAB-03): numbers update at once, but a changed order or filter membership is applied
 * at most once every 5 s and is deferred while `hold` is true. A change of `userKey` (the engineer changed sort,
 * filter, search or page size) applies immediately.
 */
export function useStableOrder(order: string[], allCodes: string[], userKey: string, hold: boolean) {
  const [applied, setApplied] = useState(order);
  const [pending, setPending] = useState(false);
  const lastApply = useRef(0);
  const lastUserKey = useRef(userKey);
  const latestOrder = useRef(order);
  latestOrder.current = order;
  const timer = useRef<ReturnType<typeof setTimeout>>();
  const same = useMemo(() => applied.length === order.length && applied.every((c, i) => c === order[i]), [applied, order]);

  const apply = useCallback(() => {
    clearTimeout(timer.current);
    timer.current = undefined;
    lastApply.current = Date.now();
    setApplied(latestOrder.current);
    setPending(false);
  }, []);

  useEffect(() => {
    if (lastUserKey.current !== userKey || (!applied.length && order.length)) {
      lastUserKey.current = userKey;
      apply();
      return;
    }
    if (same) {
      clearTimeout(timer.current);
      timer.current = undefined;
      setPending(false);
      return;
    }
    setPending(true);
    if (hold) {
      clearTimeout(timer.current);
      timer.current = undefined;
      return;
    }
    if (!timer.current) {
      const wait = Math.max(0, lastApply.current + REORDER_INTERVAL - Date.now());
      timer.current = setTimeout(apply, wait);
    }
  }, [order, userKey, hold, same, applied, apply]);

  useEffect(() => () => clearTimeout(timer.current), []);

  // units removed from the snapshot are never shown; filter membership changes wait for the batch
  const visibleOrder = useMemo(() => {
    const present = new Set(allCodes);
    return applied.filter((c) => present.has(c));
  }, [applied, allCodes]);

  return { order: visibleOrder, pending: pending && !same, apply };
}
