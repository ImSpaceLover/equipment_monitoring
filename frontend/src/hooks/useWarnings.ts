import { useState } from 'react';
import { diagApi, Warning } from '../api/endpoints';
import { usePolling } from './usePolling';
import { useTopic } from './useTopic';

export type WarningView = 'active' | 'acknowledged' | 'all';

export function isMlWarning(w: Warning) {
  return w.source === 'ml' || w.ruleCode === 'ML_RESIDUAL_LEVEL';
}

export function warningSummary(warnings: Warning[], code: string) {
  const unit = warnings.filter((w) => w.equipmentId === code);
  const acknowledged = unit.filter((w) => w.status === 'acknowledged');
  return {
    level: unit.reduce((max, w) => w.status === 'active' ? Math.max(max, w.level ?? 0) : max, 0),
    acknowledged: acknowledged.length,
    mlAcknowledged: acknowledged.some(isMlWarning),
  };
}

/** Keep open events independent of the history limit and the selected view. */
export function useWarnings(interval = 15000) {
  const [view, setView] = useState<WarningView>('active');
  const open = usePolling(() => diagApi.warnings('open'), interval);
  const history = usePolling(
    () => view === 'all' ? diagApi.warnings('reset') : Promise.resolve([]),
    view === 'all' ? interval : null, [view],
  );

  function reload() {
    void open.reload();
    if (view === 'all') void history.reload();
  }

  useTopic<Warning>('/topic/warnings', (event) => {
    const id = event?.id ?? event?.alertId;
    if (id == null) return;
    open.setData((list) => {
      const rest = (list ?? []).filter((w) => w.id !== id);
      return event.status === 'reset' ? rest : [{ ...list?.find((w) => w.id === id), ...event, id }, ...rest];
    });
    // Supersede any REST request that started before the event.
    reload();
  });

  async function acknowledge(warning: Warning) {
    try {
      const updated = await diagApi.ack(warning.id, warning.level);
      // A newer level or reset can arrive by WebSocket before the POST completes.
      if (updated?.status === 'acknowledged') {
        open.setData((list) => list?.map((w) =>
          w.id === warning.id && w.level === updated.level ? updated : w));
      }
    } finally {
      reload();
    }
  }

  const warnings = open.data ?? [];
  const all = view === 'all';
  return {
    view, setView, reload, acknowledge, warnings,
    rows: all ? [...warnings, ...(history.data ?? [])] : warnings.filter((w) => w.status === view),
    loading: open.loading || (all && history.loading),
    error: !!open.error || (all && !!history.error),
    available: !!open.data && !open.error,
  };
}
