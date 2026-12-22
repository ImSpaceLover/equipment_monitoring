import { useCallback, useReducer } from 'react';
import { eqLabel } from '../../../utils/labels';
import { monitorApi } from './api';
import { ACK_MESSAGES, AckTarget, ackReducer, classifyAckError, initialAck } from './warnings';
import type { MonitorWarning } from './types';

/**
 * Acknowledgement from the current strip (ALM-03). The request is bound to the warning ID, unit and displayed
 * level captured at action time. No optimistic clearing: the server response is merged by ID, then the context
 * and the live snapshot are reconciled.
 */
export function useAck(opts: {
  mergeWarning: (w: MonitorWarning) => void;
  reconcile: () => Promise<unknown>;
  announce: (t: string) => void;
}) {
  const [machine, dispatch] = useReducer(ackReducer, undefined, initialAck);
  const { mergeWarning, reconcile, announce } = opts;

  const send = useCallback(async (target: AckTarget) => {
    try {
      const updated = await monitorApi.ack(target.id, target.level);
      dispatch({ type: 'success', id: target.id, warning: updated ?? { id: target.id } });
      if (updated && updated.id === target.id) mergeWarning(updated);
      announce(`${eqLabel(target.equipmentId)}: предупреждение уровня ${target.level} квитировано`);
      await reconcile();
    } catch (e) {
      const kind = classifyAckError(e);
      dispatch({ type: 'failure', id: target.id, kind });
      if (kind === 'conflict') announce(ACK_MESSAGES.conflict);
      if (kind === 'forbidden') announce(ACK_MESSAGES.forbidden);
      // reload the affected warning before anything else; a timeout is reconciled before retry is offered
      await reconcile();
      if (kind === 'timeout') {
        dispatch({ type: 'reconciled', id: target.id });
        announce(ACK_MESSAGES.timeout);
      }
    }
  }, [announce, mergeWarning, reconcile]);

  const request = useCallback((w: MonitorWarning, historical: boolean) => {
    const target: AckTarget = { id: w.id, equipmentId: w.equipmentId ?? '', level: w.level ?? 0, raisedAt: w.raisedAt };
    dispatch({ type: 'request', target, historical });
    if (!historical) void send(target);
    return target;
  }, [send]);

  const confirm = useCallback((target: AckTarget) => {
    dispatch({ type: 'confirm', id: target.id });
    void send(target);
  }, [send]);

  const cancel = useCallback((id: number) => dispatch({ type: 'cancel', id }), []);
  const dismiss = useCallback((id: number) => dispatch({ type: 'dismiss', id }), []);

  return { machine, request, confirm, cancel, dismiss };
}
