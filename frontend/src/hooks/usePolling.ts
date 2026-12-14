import { useCallback, useEffect, useRef, useState } from 'react';

/** Load data with a loader; optionally re-run every `intervalMs` (null = no polling). */
export function usePolling<T>(loader: () => Promise<T>, intervalMs: number | null, deps: unknown[] = []) {
  const [data, setData] = useState<T | undefined>(undefined);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<unknown>(null);
  const ref = useRef(loader);
  ref.current = loader;
  const reload = useCallback(async () => {
    try {
      const d = await ref.current();
      setData(d);
      setError(null);
      return d;
    } catch (e) {
      setError(e);
      return undefined;
    } finally {
      setLoading(false);
    }
  }, []);
  useEffect(() => {
    setLoading(true);
    void reload();
    if (!intervalMs) return;
    const t = setInterval(() => void reload(), intervalMs);
    return () => clearInterval(t);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [intervalMs, reload, ...deps]);
  return { data, setData, loading, error, reload };
}
