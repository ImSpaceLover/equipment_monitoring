// Transport state of the workspace (ENG-03).
import type { ConnectionState } from './components/MonitorHeader';

/** ENG-03: «Обновление по запросу» while HTTP polling works without the socket; «Нет связи» when both fail. */
export function connectionState(o: { stompUp: boolean; httpFailed: boolean; hasData: boolean; reconciling: boolean }): ConnectionState {
  if (o.httpFailed) return o.stompUp ? 'degraded' : 'offline';
  if (!o.hasData) return 'connecting';
  if (o.stompUp) return o.reconciling ? 'reconciling' : 'live';
  return 'polling';
}
