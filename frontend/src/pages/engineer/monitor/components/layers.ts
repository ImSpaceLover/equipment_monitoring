import { useEffect, useState } from 'react';

// Count of open menus/popovers of the workspace. Live reordering of the fleet waits while any is open (TAB-03).
let open = 0;
const listeners = new Set<(n: number) => void>();
const emit = () => listeners.forEach((l) => l(open));

export function openLayer(): () => void {
  open++;
  emit();
  let closed = false;
  return () => {
    if (closed) return;
    closed = true;
    open = Math.max(0, open - 1);
    emit();
  };
}

/** Register a layer while `active` is true. */
export function useLayer(active: boolean) {
  useEffect(() => (active ? openLayer() : undefined), [active]);
}

export function useOpenLayers(): number {
  const [n, setN] = useState(open);
  useEffect(() => {
    listeners.add(setN);
    return () => { listeners.delete(setN); };
  }, []);
  return n;
}
