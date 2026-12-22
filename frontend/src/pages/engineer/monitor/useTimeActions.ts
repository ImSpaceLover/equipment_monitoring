// Time actions of the workspace (TIME-02..04, CMP-01): one place that turns an engineer's intent for a scope
// (all linked charts, or one chart) into reducer actions, validating against the archive bounds first.
import { Dispatch, useMemo } from 'react';
import { durationLabel, mskDateTime, Range, toIso, toMs } from './format';
import { SIGNALS, SignalKey } from './registry';
import {
  CompareSpec, durationOf, effectiveCompare, effectiveTime, globalWindow, GLOBAL, MonitorAction, MonitorState, overrideKey,
  overrideOf, plotWindow, scopeOf, TimeContext,
} from './state';
import {
  alignToHours, Bounds, centreOn, checkDurationChange, compareRange, durationMs, HOUR, MIN, roundOutward, shiftRange,
  validateCompare,
} from './time';

/** `null` = all linked charts; a key = that chart (its own period, created on first local change). */
export type Target = SignalKey | null;

export interface TimeFeedback {
  info: (text: string) => void;
  error: (text: string) => void;
  announce: (text: string) => void;
}

export function useTimeActions(state: MonitorState, dispatch: Dispatch<MonitorAction>, modelTo: string | null, bounds: Bounds, fb: TimeFeedback) {
  return useMemo(() => {
    const eq = state.selected;
    const windowOf = (t: Target): Range | null => (t ? plotWindow(state, t, modelTo) : globalWindow(state, modelTo));
    const timeOf = (t: Target): TimeContext => (t ? effectiveTime(state, t) : state.time);
    const compareOf = (t: Target): CompareSpec | null => (t ? effectiveCompare(state, t) : state.compare);
    const scopeId = (t: Target) => (t ? scopeOf(state, t) : GLOBAL);
    const label = (t: Target) => (t ? `«${SIGNALS[t].label}»` : 'связанных графиков');

    const setLocal = (key: SignalKey, time: TimeContext, compare: CompareSpec | null) => {
      if (!eq) return;
      dispatch({ type: 'setOverride', override: { equipmentId: eq, key, time, compare } });
    };

    /** Apply a period (rolling or fixed) to a scope; a local target becomes a chart with its own period. */
    const applyPeriod = (t: Target, time: TimeContext): boolean => {
      const spec = compareOf(t);
      const nextA = time.mode === 'fixed' ? time.range : (modelTo ? { from: toIso(toMs(modelTo)! - time.durationMinutes * MIN), to: modelTo } : null);
      if (nextA) {
        const err = checkDurationChange(spec, nextA, bounds);
        if (err) { fb.error(err); return false; }
      }
      if (t) {
        setLocal(t, time, spec);
        fb.announce(`Свой период ${label(t)}: ${time.mode === 'live' ? `последние ${durationLabel(time.durationMinutes)}` : mskRange(time.range)}`);
        return true;
      }
      if (time.mode === 'live') dispatch({ type: 'setDuration', minutes: time.durationMinutes });
      else dispatch({ type: 'setFixedRange', range: time.range, reason: time.reason ?? 'period' });
      fb.announce(time.mode === 'live' ? `Последние ${durationLabel(time.durationMinutes)}` : `Период ${mskRange(time.range)}`);
      return true;
    };

    const fixed = (t: Target, range: Range, reason: 'period' | 'navigate' | 'zoom' = 'period'): TimeContext =>
      ({ mode: 'fixed', range, liveDurationMinutes: durationOf(timeOf(t)), reason });

    /** «Назад»/«Вперёд»: a rolling period is pinned first, then moved by exactly one duration. */
    const navigate = (t: Target, dir: -1 | 1) => {
      const r = windowOf(t);
      if (!r) return;
      const s = shiftRange(r, dir, bounds);
      if (!s.range) { fb.info(s.reason ?? 'Сдвиг недоступен'); return; }
      applyPeriod(t, fixed(t, s.range, 'navigate'));
    };
    const canNavigate = (t: Target, dir: -1 | 1) => {
      const r = windowOf(t);
      return !!r && !!shiftRange(r, dir, bounds).range;
    };

    /** «Перейти к моменту»: centre the current duration on the instant and pin the cursor there. */
    const jumpTo = (t: Target, at: number) => {
      const r = windowOf(t);
      const minutes = r ? durationMs(r) / MIN : durationOf(timeOf(t));
      const range = centreOn(at, minutes, bounds);
      if (!applyPeriod(t, fixed(t, range))) return;
      const scope = t ? overrideKey(eq ?? '', t) : GLOBAL;
      const ts = Math.max(toMs(range.from)!, Math.min(at, toMs(range.to)! - MIN));
      dispatch({ type: 'setPin', pin: { ts: toIso(ts - (ts % MIN)), frozen: range, scope } });
      fb.announce(`Курсор закреплён на ${mskDateTime(ts)}`);
    };

    /** Drag or typed zoom; «Этот график» (default) or «Все связанные». A custom B moves with A's start. */
    const zoom = (t: Target, a: number, z: number, scope: 'this' | 'all') => {
      const range = roundOutward(a, z, bounds.latest);
      if (!range) return;
      const target: Target = scope === 'all' ? null : t;
      const spec = compareOf(target);
      const cur = windowOf(target);
      let compare = spec;
      if (spec?.preset === 'custom' && cur) {
        const B = compareRange(cur, spec);
        if (B) compare = { preset: 'custom', customFrom: toIso(toMs(B.from)! + (toMs(range.from)! - toMs(cur.from)!)) };
      }
      if (target === null) {
        dispatch({ type: 'zoom', scope: 'global', range });
        if (compare !== spec) dispatch({ type: 'setCompare', compare });
      } else if (eq) {
        dispatch({ type: 'zoom', scope: 'local', equipmentId: eq, key: target, range, compare });
        if (compare !== spec) setLocal(target, fixed(target, range, 'zoom'), compare);
      }
      fb.announce(`Масштаб ${mskRange(range)}`);
    };
    const zoomBack = (t: Target, scope: 'this' | 'all') => dispatch({ type: 'zoomBack', scope: scope === 'all' ? GLOBAL : scopeId(t) });

    /** Comparison for a scope. A fixed (custom) B pins a rolling A; identical or future B is rejected. */
    const setCompare = (t: Target, spec: CompareSpec | null): boolean => {
      const A = windowOf(t);
      if (spec && A) {
        const c = validateCompare(A, compareRange(A, spec), bounds);
        if (c.error) { fb.error(c.error); return false; }
        if (c.warning) fb.info(c.warning);
      }
      const fixA = spec?.preset === 'custom' && A ? A : undefined;
      if (t) {
        const time = timeOf(t);
        setLocal(t, fixA && time.mode === 'live' ? fixed(t, fixA) : time, spec);
      } else dispatch({ type: 'setCompare', compare: spec, fixA });
      fb.announce(spec ? `Сравнение ${label(t)} включено` : `Сравнение ${label(t)} убрано`);
      return true;
    };

    /** «Выровнять по часам»: whole model hours for A (and a custom B start). */
    const alignHours = (t: Target) => {
      const A = windowOf(t);
      if (!A) return;
      const spec = compareOf(t);
      const range = alignToHours(A, bounds.latest);
      const compare = spec?.preset === 'custom' && spec.customFrom
        ? { preset: 'custom' as const, customFrom: toIso(Math.floor(toMs(spec.customFrom)! / HOUR) * HOUR) } : spec;
      if (t) setLocal(t, fixed(t, range), compare);
      else {
        dispatch({ type: 'setFixedRange', range, reason: 'period' });
        if (compare !== spec) dispatch({ type: 'setCompare', compare });
      }
      fb.announce(`Выровнено по часам: ${mskRange(range)}`);
    };

    const pin = (t: Target, ts: number | null) => {
      if (ts === null) {
        dispatch({ type: 'setPin', pin: null });
        return;
      }
      const frozen = windowOf(t);
      if (!frozen) return;
      dispatch({ type: 'setPin', pin: { ts: toIso(ts), frozen, scope: scopeId(t) } });
    };

    const relink = (key: SignalKey) => {
      if (!eq) return;
      dispatch({ type: 'removeOverride', id: overrideKey(eq, key) });
      fb.announce(`«${SIGNALS[key].label}» использует общий период`);
    };

    return {
      windowOf, timeOf, compareOf, scopeId, applyPeriod, navigate, canNavigate, jumpTo, zoom, zoomBack, setCompare, alignHours,
      pin, relink, hasOverride: (k: SignalKey) => !!overrideOf(state, k),
    };
  }, [state, dispatch, modelTo, bounds, fb]);
}

export type TimeActions = ReturnType<typeof useTimeActions>;

function mskRange(r: Range): string {
  return `${mskDateTime(r.from)} – ${mskDateTime(r.to)}`;
}
