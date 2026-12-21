import { useCallback, useEffect, useRef, useState } from 'react';

/** Load data with a loader; optionally re-run every `intervalMs` (null = no polling). */
export function usePolling<T>(loader: () => Promise<T>, intervalMs: number | null, deps: unknown[] = []) {
  const [data, setData] = useState<T | undefined>(undefined);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<unknown>(null);
  const ref = useRef(loader);
  // Manual refreshes supersede older snapshots. A slow poll should still get to finish.
  const generation = useRef(0);
  const pending = useRef(false);
  ref.current = loader;
  const reload = useCallback(async () => {
    const request = ++generation.current;
    pending.current = true;
    try {
      const d = await ref.current();
      if (request !== generation.current) return;
      setData(d);
      setError(null);
      return d;
    } catch (e) {
      if (request === generation.current) setError(e);
      return undefined;
    } finally {
      if (request === generation.current) {
        pending.current = false;
        setLoading(false);
      }
    }
  }, []);
  useEffect(() => {
    setLoading(true);
    void reload();
    const t = intervalMs ? setInterval(() => { if (!pending.current) void reload(); }, intervalMs) : undefined;
    return () => {
      ++generation.current;
      clearInterval(t);
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [intervalMs, reload, ...deps]);
  return { data, setData, loading, error, reload };
}
