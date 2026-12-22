// Expanded chart of one signal (TIME-02..04, CMP-01/02, SEL-01): axes, units and statistic, compatible overlays,
// legend toggle/isolate, drag or typed zoom per scope, pinned cursor with keyboard, A/B comparison on an
// elapsed-offset axis with paired readout and Δ, values table and the calculation explanation of a thermal minute.
import { KeyboardEvent, PointerEvent, useEffect, useMemo, useRef, useState } from 'react';
import { Button, Dropdown, Modal, Select, Tooltip } from 'antd';
import type { MenuProps } from 'antd';
import { ClockCircleOutlined, CloseOutlined, DownOutlined, LeftOutlined, RightOutlined } from '@ant-design/icons';
import { ChartCanvas } from '../../../../components/TimeChart';
import { eqLabel, monitorQualityLabel, monitorSourceLabel } from '../../../../utils/labels';
import {
  buildOption, COLOR_A, COLOR_B, GRID, OVERLAY_COLORS, PlotLine, xTicks, yDomain,
} from '../chart';
import {
  bucketLabel, comparePoints, counterpart, coverageText, exceedText, pointAt, pointLines, pointValueText, statLabel, fitGuide, recordedFit,
} from '../compare';
import { intervalLabel, mskDate, mskDateTime, mskTime, Range, toIso, toMs } from '../format';
import { headerHint } from '../hints';
import { EXPLAINABLE, quantityLabel, SIGNALS, SignalKey, TEMP_OVERLAYS } from '../registry';
import { expandedRequest, findError, findSeries, seriesErrorText } from '../series';
import { GLOBAL, MonitorState, pinOf, TimeContext, zoomDepth } from '../state';
import { useSeries } from '../hooks';
import {
  Bounds, compareRange, durationMs, EXPANDED_POINTS, hourlyUnavailable, isHourly, mapToB, MIN, moveCursor, nearestIndex,
  neighbourValid, offsetClock, stepChoices, stepLabel, tickInterval,
} from '../time';
import type { EquipmentContext, SeriesDto, SeriesPointDto } from '../types';
import type { TimeActions } from '../useTimeActions';
import CompareMenu from './CompareMenu';
import { MomentDialog, PeriodDialog } from './PeriodDialog';
import SourceHint from './SourceHint';
import { useElementWidth } from './Sparkline';
import { useLayer } from './layers';

export interface ExpandedPlotProps {
  k: SignalKey | null;
  equipmentId: string;
  userId: string;
  activeCount: number | null;
  warningsKnown: boolean;
  context: EquipmentContext | null;
  modelTo: string | null;
  bounds: Bounds;
  state: MonitorState;
  actions: TimeActions;
  onClose: () => void;
  onSolo: (k: SignalKey) => void;
  onRestoreSet: () => void;
  onExplain: (ts: string) => void;
  onReturnLive: () => void;
}

function useNarrow(limit = 768) {
  const [n, setN] = useState(() => typeof window !== 'undefined' && window.innerWidth < limit);
  useEffect(() => {
    const on = () => setN(window.innerWidth < limit);
    window.addEventListener('resize', on);
    return () => window.removeEventListener('resize', on);
  }, [limit]);
  return n;
}

const has = (p: SeriesPointDto | null | undefined) => !!p && p.value !== null && p.value !== undefined && Number.isFinite(p.value);
const lastValid = (s: SeriesDto | null | undefined) => {
  const pts = s?.points ?? [];
  for (let i = pts.length - 1; i >= 0; i--) if (has(pts[i])) return pts[i];
  return null;
};

export default function ExpandedPlot(p: ExpandedPlotProps) {
  const narrow = useNarrow();
  useLayer(!!p.k);
  return (
    <Modal open={!!p.k} onCancel={p.onClose} footer={null} closable={false} title={null} destroyOnClose
      width={narrow ? '100vw' : 'min(1180px, calc(100vw - 48px))'} className={`cb-xmodal${narrow ? ' cb-modal-full' : ''}`}
      wrapClassName="cobalt-dialog-wrap" aria-labelledby="xplot-title">
      {p.k && <PlotBody {...p} k={p.k} narrow={narrow} />}
    </Modal>
  );
}

type Scope = 'this' | 'all';

function PlotBody(p: ExpandedPlotProps & { k: SignalKey; narrow: boolean }) {
  const { k, state, actions } = p;
  const d = SIGNALS[k];
  const overridden = actions.hasOverride(k);
  const [scope, setScope] = useState<Scope>('this');
  const effScope: Scope = overridden ? 'this' : scope;
  /** where period, navigation and comparison changes made here apply */
  const target = effScope === 'all' ? null : k;
  const A = actions.windowOf(k);
  const time = actions.timeOf(k);
  const spec = actions.compareOf(k);
  const B = A && spec ? compareRange(A, spec) : null;
  const scopeId = actions.scopeId(k);
  const pin = pinOf(state, scopeId);
  const pinned = pin ? toMs(pin.ts) : null;
  const offsetMode = !!B;

  const [overlays, setOverlays] = useState<SignalKey[]>([]);
  const [hidden, setHidden] = useState<string[]>([]);
  const [step, setStep] = useState<number | null>(null);
  const [hover, setHover] = useState<number | null>(null);
  const [drag, setDrag] = useState<{ a: number; b: number } | null>(null);
  const [table, setTable] = useState(false);
  const [dialog, setDialog] = useState<null | 'period' | 'local' | 'moment' | 'zoom'>(null);
  const [minute, setMinute] = useState<number | null>(null);
  const dragStart = useRef<number | null>(null);
  const [wrapRef, width] = useElementWidth<HTMLDivElement>();

  const hourly = isHourly(k);
  const choices = A ? stepChoices(A, EXPANDED_POINTS, hourly) : [];
  const chosen = step !== null && choices.includes(step) ? step : undefined;
  const activeOverlays = offsetMode ? [] : overlays;
  const req = useMemo(() => (A ? expandedRequest(k, activeOverlays, A, B, chosen) : null),
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [k, activeOverlays.join(','), A?.from, A?.to, B?.from, B?.to, chosen]);
  const tooShort = hourly && hourlyUnavailable(A);
  const series = useSeries(tooShort ? null : p.equipmentId, req?.windows ?? [], { live: time.mode === 'live' && !pin, userId: p.userId });
  const sA = findSeries(series.data, 'A', k);
  const sB = findSeries(series.data, 'B', k);
  const errA = findError(series.data, 'A', k);
  const errB = findError(series.data, 'B', k);
  const stepSec = Number(sA?.stepSeconds ?? req?.step ?? 60);
  const stepMs = stepSec * 1000;

  // ---------- lines ----------
  const aFrom = A ? toMs(A.from)! : 0;
  const bFrom = B ? toMs(B.from)! : 0;
  const kind = d.plot ?? 'line';
  const lines: PlotLine[] = [];
  if (sA) {
    lines.push({
      id: 'A', key: k, color: COLOR_A, marker: 'circle', points: sA.points, origin: offsetMode ? aFrom : 0, kind,
      name: offsetMode ? `A · ${mskDate(A!.from)}` : `${d.label}${hourly ? ' · за час' : ` · шаг ${stepLabel(stepSec)}`}`, slot: offsetMode ? 0 : undefined,
    });
  }
  if (offsetMode && sB) {
    lines.push({ id: 'B', key: k, color: COLOR_B, dashed: true, marker: 'rect', points: sB.points, origin: bFrom, kind, name: `B · ${mskDate(B!.from)}`, slot: 1 });
  }
  if (!offsetMode) {
    activeOverlays.forEach((o, i) => {
      const s = findSeries(series.data, 'A', o) ?? findSeries(series.data, 'A2', o);
      if (!s) return;
      const st = Number(s.stepSeconds ?? stepSec);
      lines.push({
        id: o, key: o, color: OVERLAY_COLORS[i % OVERLAY_COLORS.length], marker: 'circle', points: s.points, origin: 0,
        kind: SIGNALS[o].plot ?? 'line', name: `${SIGNALS[o].label} · ${isHourly(o) ? 'за час' : `шаг ${stepLabel(st)}`}`,
      });
    });
    const ml = k === 'ML_PREDICTED' ? sA : activeOverlays.includes('ML_PREDICTED') ? findSeries(series.data, k === 'TOP_OIL' || !isHourly(k) ? 'A2' : 'A', 'ML_PREDICTED') : null;
    if (ml && ml.points.some((x) => typeof x.measured === 'number')) {
      lines.push({
        id: 'measured', key: 'TOP_OIL', color: OVERLAY_COLORS[3], marker: 'circle', points: ml.points, origin: 0, kind: 'step', dotted: true,
        pick: (x) => x.measured, name: 'Масло, среднее за час (измерение)',
      });
    }
  }
  // ±FIT guides only from the FIT recorded for each hour (unknown hours get no guide), for A and, when comparing, B
  const guideSources: { id: string; s: SeriesDto | undefined; origin: number }[] = k === 'E'
    ? [{ id: 'fit', s: sA, origin: offsetMode ? aFrom : 0 }, ...(offsetMode ? [{ id: 'fitB', s: sB, origin: bFrom }] : [])] : [];
  for (const g of guideSources) {
    if (!g.s || !g.s.points.some((x) => recordedFit(x) !== null)) continue;
    const name = g.id === 'fit' ? `Порог ±FIT за час (записанный)${offsetMode ? ' · A' : ''}` : 'Порог ±FIT за час (записанный) · B';
    const color = g.id === 'fit' ? '#7d8aa3' : '#b49abc';
    lines.push({ id: g.id, key: 'E', color, marker: 'circle', points: g.s.points, origin: g.origin, kind: 'step', dotted: true, width: 1.4,
      pick: recordedFit, name });
    lines.push({ id: `${g.id}-`, key: 'E', color, marker: 'circle', points: g.s.points, origin: g.origin, kind: 'step', dotted: true, width: 1.4,
      pick: (x) => { const f = recordedFit(x); return f === null ? null : -f; }, name });
  }
  const legendId = (id: string) => (id.endsWith('-') ? id.slice(0, -1) : id);
  const visible = lines.filter((l) => !hidden.includes(legendId(l.id)));
  const legend = lines.filter((l) => !l.id.endsWith('-'));
  const fitA = k === 'E' && sA ? fitGuide(sA.points) : null;

  // ---------- geometry ----------
  const D = A ? durationMs(A) : 1;
  const xMin = offsetMode ? 0 : aFrom;
  const xMax = offsetMode ? D : aFrom + D;
  const chartH = p.narrow ? 240 : 320;
  const plotW = Math.max(10, width - GRID.left - GRID.right);
  const plotH = chartH - GRID.top - GRID.bottom;
  const y = yDomain(k, visible.length ? visible : lines);
  const ticks = xTicks(xMin, xMax, tickInterval(D, p.narrow ? 4 : 7), offsetMode);
  const shade = useMemo(() => {
    const out: { from: number; to: number; color?: string }[] = [];
    const ext = p.context?.extents;
    if (!A || !ext || !Object.keys(ext).length) return out;
    const add = (r: Range, origin: number, color?: string) => {
      const e = ext[k];
      const a = toMs(r.from)!;
      const z = toMs(r.to)!;
      if (!e) { out.push({ from: a - origin, to: z - origin, color }); return; }
      const ea = toMs(e.from)!;
      const ez = toMs(e.to)!;
      if (a < ea) out.push({ from: a - origin, to: Math.min(ea, z) - origin, color });
      if (ez < z) out.push({ from: Math.max(ez, a) - origin, to: z - origin, color });
    };
    add(A, offsetMode ? aFrom : 0);
    if (B && offsetMode) add(B, bFrom, '#f3ecf5');
    return out;
  }, [A, B, p.context, k, offsetMode, aFrom, bFrom]);
  const versions = useMemo(() => {
    const out: { x: number; label: string; at: number }[] = [];
    const scan = (s: SeriesDto | undefined, origin: number, tag: string) => {
      let prev: string | null = null;
      for (const x of s?.points ?? []) {
        const v = x.mixedVersions ? 'mixed' : x.modelVersion ?? null;
        if (v && prev && v !== prev && v !== 'mixed' && prev !== 'mixed') {
          out.push({ x: toMs(x.ts)! - origin, label: `${tag}${prev} → ${v}`, at: toMs(x.ts)! });
        }
        if (v) prev = v;
      }
    };
    if (hourly) {
      scan(sA, offsetMode ? aFrom : 0, offsetMode ? 'A: ' : '');
      if (offsetMode) scan(sB, bFrom, 'B: ');
    }
    return out;
  }, [sA, sB, hourly, offsetMode, aFrom, bFrom]);
  const option = useMemo(() => buildOption({
    key: k, lines: visible, xMin, xMax, ticks, offsetMode, y, stepMs, plotWidth: plotW, shade, versions,
  }), // eslint-disable-next-line react-hooks/exhaustive-deps
  [visible.map((l) => l.id + l.points.length + (l.points[0]?.ts ?? '')).join(','), series.data, xMin, xMax, offsetMode, y.min, y.max, y.step, plotW, shade, versions, k]);

  const toX = (tA: number) => (offsetMode ? tA - aFrom : tA);
  const toPx = (x: number) => GRID.left + ((x - xMin) / Math.max(1, xMax - xMin)) * plotW;
  const toPy = (v: number) => GRID.top + (1 - (v - y.min) / Math.max(1e-9, y.max - y.min)) * plotH;
  const pxToA = (px: number) => {
    const x = xMin + ((px - GRID.left) / plotW) * (xMax - xMin);
    return offsetMode ? aFrom + x : x;
  };
  const snap = (tA: number) => {
    const pts = sA?.points ?? [];
    const i = nearestIndex(pts, tA);
    return i >= 0 ? toMs(pts[i].ts)! : Math.floor(tA / MIN) * MIN;
  };

  // ---------- cursor ----------
  const cursor = pinned ?? hover;
  const aPt = cursor !== null ? pointAt(sA, cursor) : lastValid(sA);
  const bPt = B && sB ? (aPt ? counterpart(aPt, A!, B, sB.points) : cursor !== null ? pointAt(sB, mapToB(cursor, A!, B)) : null) : null;
  const pair = B ? comparePoints(k, aPt, bPt, { A: A!, B, seriesA: sA, seriesB: sB }) : null;
  const gap = pinned !== null && sA && !has(aPt);
  const near = gap && sA ? neighbourValid(sA.points, pinned!) : null;
  const atLabel = cursor !== null ? (offsetMode ? offsetClock(cursor - aFrom) : `${mskTime(cursor)} МСК`) : '';
  const srcLabel = monitorSourceLabel(sA?.source ?? d.source);

  const pinAt = (t: number | null) => actions.pin(k, t);
  const onKey = (e: KeyboardEvent<HTMLDivElement>) => {
    if (['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(e.key)) {
      e.preventDefault();
      const next = moveCursor(sA?.points ?? [], cursor, e.key);
      if (next === null) return;
      if (pinned !== null) pinAt(next);
      else setHover(next);
    } else if (e.key === 'Enter' || e.key === ' ') {
      e.preventDefault();
      const t = cursor ?? (lastValid(sA) ? toMs(lastValid(sA)!.ts) : null);
      if (t !== null) pinAt(t);
    } else if (e.key === 'Escape' && pinned !== null) {
      // Escape releases the cursor first (innermost layer), restoring the prior rolling or fixed mode
      e.preventDefault();
      e.stopPropagation();
      pinAt(null);
    }
  };
  const localX = (e: PointerEvent<HTMLDivElement>) => e.clientX - e.currentTarget.getBoundingClientRect().left + GRID.left;
  const onDown = (e: PointerEvent<HTMLDivElement>) => {
    if (e.button !== 0) return;
    dragStart.current = localX(e);
    e.currentTarget.setPointerCapture?.(e.pointerId);
  };
  const onMove = (e: PointerEvent<HTMLDivElement>) => {
    const x = localX(e);
    if (dragStart.current !== null && Math.abs(x - dragStart.current) > 5) setDrag({ a: dragStart.current, b: x });
    if (pinned === null) setHover(snap(pxToA(x)));
  };
  const onUp = (e: PointerEvent<HTMLDivElement>) => {
    const start = dragStart.current;
    dragStart.current = null;
    const x = localX(e);
    if (drag && start !== null) {
      setDrag(null);
      actions.zoom(k, pxToA(Math.min(start, x)), pxToA(Math.max(start, x)), effScope);
      return;
    }
    setDrag(null);
    pinAt(snap(pxToA(x)));
  };

  // ---------- header bits ----------
  const zoomScopeId = effScope === 'all' ? GLOBAL : scopeId;
  const canZoomBack = zoomDepth(state, zoomScopeId) > 0;
  const dateLabel = (r: Range) => {
    const same = mskDate(r.from) === mskDate(toMs(r.to)! - MIN);
    return same ? `${mskDate(r.from)}  ${intervalLabel(r.from, r.to).replace(' МСК', '').replace('–', ' – ')}` : intervalLabel(r.from, r.to).replace(' МСК', '');
  };
  const overlayChoices = TEMP_OVERLAYS.includes(k) ? TEMP_OVERLAYS.filter((o) => o !== k) : [];
  const overlayItems: MenuProps['items'] = overlayChoices.map((o) => ({
    key: o,
    label: <span>{overlays.includes(o) ? '✓ ' : ''}{SIGNALS[o].label}</span>,
    onClick: () => setOverlays((cur) => (cur.includes(o) ? cur.filter((x) => x !== o) : [...cur, o].slice(0, 3))),
  }));
  const stepItems: MenuProps['items'] = choices.map((s, i) => ({ key: String(s), label: `${stepLabel(s)}${i === 0 ? ' · авто' : ''}`, onClick: () => setStep(i === 0 ? null : s) }));
  const unaligned = hourly && A && (toMs(A.from)! % 3_600_000 !== 0 || (B && toMs(B.from)! % 3_600_000 !== 0));
  const explainable = EXPLAINABLE.includes(k);
  const explainPt = pinned !== null ? aPt : null;
  const minutes = explainPt ? minutesOf(explainPt) : [];
  useEffect(() => setMinute(null), [explainPt?.ts]);
  const empty = !!sA && !sA.points.some(has) && !series.loading;
  const allRange = A ? `${mskDateTime(A.from)} – ${mskDateTime(A.to)}` : '';
  const toggle = (id: string) => setHidden((h) => {
    if (h.includes(id)) return h.filter((x) => x !== id);
    const remaining = legend.filter((l) => !h.includes(l.id) && l.id !== id);
    return remaining.length ? [...h, id] : h; // keep at least one series visible
  });
  const isolate = (id: string) => setHidden(legend.map((l) => l.id).filter((x) => x !== id));
  const periodFor = (t: TimeContext) => actions.applyPeriod(target, t);

  return (
    <div className="cb-x cobalt" data-testid="expanded-plot">
      <div className="cb-x-head">
        <h2 id="xplot-title" className="cb-x-title">
          <span data-testid="xplot-eq">{eqLabel(p.equipmentId)}</span><span className="dot" aria-hidden="true">·</span><span>{d.label}</span>
          <SourceHint name={d.label} lines={headerHint(k, { modelTo: p.modelTo })} />
        </h2>
        {overridden
          ? <span className="cb-chip" data-testid="local-chip"><ClockCircleOutlined aria-hidden /> Свой период</span>
          : <Button className="cb-chip-btn" icon={<ClockCircleOutlined aria-hidden />} onClick={() => setDialog('local')} data-testid="own-period">Свой период</Button>}
        <span className={`cb-x-alarms${p.activeCount ? ' on' : ''}`} data-testid="xplot-alarms">
          {!p.warningsKnown ? 'Предупреждения: неизвестно' : p.activeCount ? `Активных предупреждений: ${p.activeCount}` : 'Нет активных предупреждений'}
        </span>
        <span className="spacer" />
        {overridden && <button type="button" className="link-btn cb-x-relink" onClick={() => actions.relink(k)} data-testid="relink">Как у всех</button>}
        <button type="button" className="cb-x-close" aria-label="Закрыть" onClick={p.onClose}><CloseOutlined aria-hidden /></button>
      </div>

      <div className="cb-x-bar">
        <Tooltip title={actions.canNavigate(k, -1) ? 'Назад на один период' : 'Раньше данных нет'}>
          <Button className="cb-x-nav" aria-label="Назад на один период" icon={<LeftOutlined aria-hidden />} disabled={!actions.canNavigate(k, -1)}
            onClick={() => actions.navigate(target, -1)} />
        </Tooltip>
        <Button className="cb-x-period" onClick={() => setDialog('period')} data-testid="xplot-period" title={time.mode === 'live' ? `Последние ${Math.round(D / 3_600_000)} ч` : undefined}>
          <span className="tag">A</span><span className="mono">{A ? dateLabel(A) : '—'}</span><DownOutlined aria-hidden />
        </Button>
        <Tooltip title={actions.canNavigate(k, 1) ? 'Вперёд на один период' : 'Дальше будущее время модели'}>
          <Button className="cb-x-nav" aria-label="Вперёд на один период" icon={<RightOutlined aria-hidden />} disabled={!actions.canNavigate(k, 1)}
            onClick={() => actions.navigate(target, 1)} />
        </Tooltip>
        <CompareMenu value={spec} A={A} bounds={p.bounds} testId="xplot-compare" onChange={(s) => actions.setCompare(target, s)} />
        <span className="spacer" />
        <span className="cb-x-step">
          <span>МСК</span><span aria-hidden="true">·</span>
          <Dropdown trigger={['click']} menu={{ items: stepItems, selectable: true, selectedKeys: [String(stepSec)] }} disabled={choices.length < 2}>
            <button type="button" className="link-btn" data-testid="xplot-step" aria-haspopup="menu">Шаг {stepLabel(stepSec)}{choices.length > 1 && <DownOutlined aria-hidden />}</button>
          </Dropdown>
        </span>
      </div>

      <div className="cb-x-axis">
        <span>{quantityLabel(k)}<span aria-hidden="true"> · </span>{statLabel(k, sA)}{hourly ? ' за час модели' : ''}</span>
        <span className="spacer" />
        {pinned !== null
          ? <span className="cb-x-pin" data-testid="pin-label"><ClockCircleOutlined aria-hidden /> Курсор закреплён <span className="mono">{offsetMode ? offsetClock(pinned - aFrom) : `${mskTime(pinned)} МСК`}</span>
            <button type="button" className="link-btn" onClick={() => pinAt(null)}>Открепить</button></span>
          : <span className="hint">Наведите, нажмите или выберите клавишами ← → момент; перетащите для масштаба</span>}
      </div>

      {legend.length > 1 && !offsetMode && (
        <div className="cb-legend" role="group" aria-label="Линии графика">
          {legend.map((l) => {
            const off = hidden.includes(l.id);
            return (
              <span key={l.id} className="cb-legend-item">
                <button type="button" aria-pressed={!off} onClick={() => toggle(l.id)} className={off ? 'off' : ''}>
                  <Swatch color={l.color} dashed={l.dashed} dotted={l.dotted} />{l.name}
                </button>
                {legend.length > 1 && <button type="button" className="link-btn iso" onClick={() => isolate(l.id)} aria-label={`Оставить только «${l.name}»`}>только</button>}
              </span>
            );
          })}
          {hidden.length > 0 && <button type="button" className="link-btn" onClick={() => setHidden([])}>Показать все</button>}
        </div>
      )}

      <div ref={wrapRef} className="cb-x-chart" style={{ height: chartH }}>
        {tooShort ? (
          <div className="cb-x-msg" role="status">
            Почасовые данные ML недоступны: период короче одного часа модели.
            <button type="button" className="link-btn" onClick={() => A && periodFor({ mode: 'fixed', range: around(A, 360, p.bounds.latest), liveDurationMinutes: 360, reason: 'period' })}>Показать 6 ч</button>
          </div>
        ) : series.error != null && !series.data ? (
          <div className="cb-x-msg" role="alert">Не удалось загрузить. {seriesErrorText(series.error)}{' '}
            <button type="button" className="link-btn" onClick={() => void series.refetch()}>Повторить</button></div>
        ) : !series.data ? (
          <div className="cb-skeleton cb-x-skel" aria-label="Загрузка графика" />
        ) : (
          <>
            <ChartCanvas option={option} height={chartH} />
            <div className="cb-x-overlay" tabIndex={0} role="group" data-testid="xplot-overlay"
              aria-label={`График «${d.label}». Стрелки влево и вправо перемещают курсор по интервалам, Home и End — к первому и последнему, Enter закрепляет, Escape снимает`}
              aria-describedby="xplot-readout"
              style={{ left: GRID.left, top: GRID.top, width: plotW, height: plotH }}
              onKeyDown={onKey} onPointerDown={onDown} onPointerMove={onMove} onPointerUp={onUp}
              onPointerLeave={() => { if (pinned === null && dragStart.current === null) setHover(null); }}>
              {cursor !== null && cursor >= aFrom && cursor < aFrom + D && (
                <div className={`cb-x-cursor${pinned !== null ? ' pinned' : ''}`} style={{ left: toPx(toX(cursor)) - GRID.left }}>
                  {has(aPt) && <span className="mk a" style={{ top: toPy(aPt!.value as number) - GRID.top }} />}
                  {has(bPt) && <span className="mk b" style={{ top: toPy(bPt!.value as number) - GRID.top }} />}
                </div>
              )}
              {drag && <div className="cb-x-drag" style={{ left: Math.min(drag.a, drag.b) - GRID.left, width: Math.abs(drag.b - drag.a) }} />}
              {hover !== null && pinned === null && !drag && (
                <div className={`cb-x-tip${toPx(toX(hover)) > width * 0.6 ? ' left' : ''}`} style={{ left: toPx(toX(hover)) - GRID.left }} role="presentation">
                  {pointLines(k, aPt, sA, srcLabel).map((t, i) => <div key={i} className={i === 1 ? 'v' : undefined}>{offsetMode && i === 0 ? `A ${t}` : t}</div>)}
                  {offsetMode && bPt && pointLines(k, bPt, sB, monitorSourceLabel(sB?.source ?? d.source)).slice(0, 2).map((t, i) => <div key={`b${i}`} className={i === 1 ? 'v' : undefined}>{i === 0 ? `B ${t}` : t}</div>)}
                </div>
              )}
            </div>
            {empty && (
              <div className="cb-x-msg over" role="status" data-testid="xplot-empty">
                Нет данных за {allRange}.{' '}
                <button type="button" className="link-btn" onClick={() => (overridden || target ? periodFor({ mode: 'live', durationMinutes: Math.max(60, Math.round(D / MIN)) }) : p.onReturnLive())}>К последним данным</button>
              </div>
            )}
            {errA && (
              <div className="cb-x-msg over" role="alert">Не удалось загрузить «{d.label}».{' '}
                <button type="button" className="link-btn" disabled={series.retrying.length > 0} onClick={() => void series.retry([{ windowId: 'A', key: k }])}>Повторить</button></div>
            )}
          </>
        )}
      </div>
      {fitA && (
        <div className="cb-x-ticknote" data-testid="fit-note" data-fit-known={fitA.known} data-fit-unknown={fitA.unknown}>
          {fitA.known > 0
            ? <span>Порог ±FIT — значение, записанное за каждый час модели ({fitA.min === fitA.max ? formatFit(fitA.min) : `${formatFit(fitA.min, false)}–${formatFit(fitA.max)}`}).</span>
            : <span>FIT за часы периода не записан — порог не показан.</span>}
          {fitA.known > 0 && fitA.unknown > 0 && <span>Нет записанного FIT за {fitA.unknown} ч — там порог не показан.</span>}
        </div>
      )}
      {versions.length > 0 && (
        <div className="cb-x-ticknote" data-testid="version-note">
          {versions.map((v, i) => <span key={i}>Смена версии ML-модели {v.label} · {mskDate(v.at)} {mskTime(v.at)} МСК</span>)}
        </div>
      )}
      {offsetMode && (
        <div className="cb-x-ticknote mono" data-testid="xplot-intervals">
          <span><Swatch color={COLOR_A} /> A {A ? `${mskDate(A.from)} ${intervalLabel(A.from, A.to)}` : ''}</span>
          <span><Swatch color={COLOR_B} dashed /> B {B ? `${mskDate(B.from)} ${intervalLabel(B.from, B.to)}` : ''}</span>
        </div>
      )}

      <div id="xplot-readout" className={`cb-readout${offsetMode ? ' pair' : ''}`} data-testid="readout" aria-live={pinned !== null ? 'polite' : 'off'}>
        <ReadCell side="A" k={k} pt={aPt} series={sA} caption={aPt ? bucketLabel(aPt) : A ? intervalLabel(A.from, A.to) : '—'} color={COLOR_A}
          note={cursor === null ? (time.mode === 'fixed' ? 'На конец периода' : 'Последнее значение') : undefined} source={srcLabel} showSource={!offsetMode}
          gap={gap ? (
            <span className="gapnote" data-testid="gap-note">Нет данных на этот момент.{' '}
              {near?.prev && <button type="button" className="link-btn" onClick={() => pinAt(toMs(near.prev!.ts))}>← {mskTime(near.prev.ts)}</button>}{' '}
              {near?.next && <button type="button" className="link-btn" onClick={() => pinAt(toMs(near.next!.ts))}>{mskTime(near.next.ts)} →</button>}
            </span>) : null} />
        {offsetMode && (
          <ReadCell side="B" k={k} pt={bPt} series={sB} dashed color={COLOR_B} source={monitorSourceLabel(sB?.source ?? d.source)}
            caption={bPt ? bucketLabel(bPt) : B && cursor !== null ? `${mskDateTime(mapToB(cursor, A!, B))}` : B ? intervalLabel(B.from, B.to) : '—'}
            gap={errB ? <span className="gapnote">Не удалось загрузить период B. <button type="button" className="link-btn" onClick={() => void series.retry([{ windowId: 'B', key: k }])}>Повторить</button></span>
              : sB && !sB.points.some(has) ? <span className="gapnote">Нет данных в периоде B</span> : null} />
        )}
        {offsetMode && (
          <div className="cb-read delta" data-testid="delta">
            <div className="cap mono">Δ A − B</div>
            {pair?.kind === 'delta' && <div className="val">{pair.text}</div>}
            {pair?.kind === 'states' && <div className="val states">{pair.text}</div>}
            {pair?.kind === 'suppressed' && <div className="reason" data-testid="delta-reason">Разница не рассчитана: {lowerFirst(pair.reason)}
              {/Выровняйте по часам/.test(pair.reason) && <> <button type="button" className="link-btn" onClick={() => actions.alignHours(target)}>Выровнять по часам</button></>}</div>}
          </div>
        )}
      </div>

      <div className="cb-x-tools">
        <span className="cb-x-scope"><span className="lbl" aria-hidden="true">Применять к:</span>
        <div className="cb-seg small" role="radiogroup" aria-label="Период, масштаб и сравнение применяются к">
          <button type="button" role="radio" aria-checked={effScope === 'this'} onClick={() => setScope('this')} data-testid="scope-this">Этот график</button>
          <Tooltip title={overridden ? 'График использует свой период. Нажмите «Как у всех», чтобы связать его с остальными' : undefined}>
            <button type="button" role="radio" aria-checked={effScope === 'all'} disabled={overridden} onClick={() => setScope('all')} data-testid="scope-all">Все связанные</button>
          </Tooltip>
        </div></span>
        <button type="button" className="link-btn" disabled={!canZoomBack} onClick={() => actions.zoomBack(k, effScope)} data-testid="zoom-back">Назад к масштабу</button>
        <button type="button" className="link-btn" onClick={() => setDialog('zoom')}>Масштаб…</button>
        <button type="button" className="link-btn" onClick={() => setDialog('moment')} data-testid="xplot-moment">Перейти к моменту…</button>
        {overlayChoices.length > 0 && (
          <Tooltip title={offsetMode ? 'При сравнении показан только выбранный параметр' : undefined}>
            <span>
              <Dropdown trigger={['click']} menu={{ items: overlayItems }} disabled={offsetMode}>
                <button type="button" className="link-btn" disabled={offsetMode} aria-haspopup="menu" data-testid="overlay-menu">Наложить{overlays.length ? ` · ${overlays.length}` : ''} <DownOutlined aria-hidden /></button>
              </Dropdown>
            </span>
          </Tooltip>
        )}
        {unaligned && <button type="button" className="link-btn" onClick={() => actions.alignHours(target)}>Выровнять по часам</button>}
        {state.soloPrev
          ? <button type="button" className="link-btn" onClick={p.onRestoreSet}>Вернуть набор</button>
          : <button type="button" className="link-btn" onClick={() => p.onSolo(k)} data-testid="solo">Оставить только этот</button>}
        <span className="spacer" />
        {explainable && (
          <span className="cb-explain">
            {explainPt && stepSec > 60 && minutes.length > 0 && (
              <Select size="small" aria-label="Минута расчёта" placeholder="Минута расчёта" value={minute ?? undefined} onChange={setMinute}
                style={{ width: 150 }} options={minutes.map((m) => ({ value: m, label: `${mskTime(m)} МСК` }))} data-testid="explain-minute" />
            )}
            <Tooltip title={!explainPt ? 'Закрепите курсор на интервале, чтобы показать расчёт' : stepSec > 60 && minute === null ? 'Интервал агрегирован: сначала выберите минуту' : undefined}>
              <span>
                <button type="button" className="link-btn" data-testid="explain" disabled={!explainPt || (stepSec > 60 && minute === null)}
                  onClick={() => explainPt && p.onExplain(toIso(stepSec > 60 ? minute! : toMs(explainPt.ts)!))}>Показать расчёт</button>
              </span>
            </Tooltip>
          </span>
        )}
      </div>

      <div className="cb-x-foot">
        <span className="note">{offsetMode ? 'Отсчёт от начала каждого периода.' : 'Время модели, МСК.'} Время в таблице оборудования остаётся текущим.</span>
        <button type="button" className="link-btn" aria-expanded={table} aria-controls="xplot-values" onClick={() => setTable((v) => !v)} data-testid="show-values">
          {table ? 'Скрыть значения' : 'Показать значения'}
        </button>
      </div>

      {table && <ValuesTable k={k} sA={sA} sB={offsetMode ? sB : undefined} A={A} B={B} cursor={cursor} source={srcLabel}
        overlays={offsetMode ? [] : activeOverlays.map((o) => findSeries(series.data, 'A', o)).filter((s): s is SeriesDto => !!s)} />}

      <PeriodDialog open={dialog === 'period' || dialog === 'local'} bounds={p.bounds} current={A} initial={time}
        title={dialog === 'local' || target ? `Свой период · ${d.label}` : 'Период связанных графиков'}
        note={dialog === 'local' || target ? <>Период применится только к «{d.label}»{spec ? ', сравнение скопировано' : ''}. Остальные графики не изменятся.</> : undefined}
        onCancel={() => setDialog(null)}
        onApply={(t) => { if (actions.applyPeriod(dialog === 'local' ? k : target, t)) setDialog(null); }} />
      <PeriodDialog open={dialog === 'zoom'} exactOnly bounds={p.bounds} current={A} initial={time} title="Масштаб" okText="Применить"
        note={effScope === 'all' ? 'Масштаб применится ко всем связанным графикам.' : `Масштаб применится к «${d.label}».`}
        onCancel={() => setDialog(null)}
        onApply={(t) => { if (t.mode === 'fixed') actions.zoom(k, toMs(t.range.from)!, toMs(t.range.to)!, effScope); setDialog(null); }} />
      <MomentDialog open={dialog === 'moment'} bounds={p.bounds} initial={cursor ?? (A ? toMs(A.to)! - MIN : null)}
        onCancel={() => setDialog(null)} onApply={(ms) => { actions.jumpTo(target, ms); setDialog(null); }} />
      <span className="sr-only" role="status">{pinned !== null ? readoutText(k, atLabel, aPt, bPt, pair) : ''}</span>
    </div>
  );
}

function around(A: Range, minutes: number, latest: number | null): Range {
  const c = (toMs(A.from)! + toMs(A.to)!) / 2;
  let from = Math.floor((c - minutes * 30_000) / MIN) * MIN;
  let to = from + minutes * MIN;
  if (latest !== null && to > latest) { to = Math.floor(latest / MIN) * MIN; from = to - minutes * MIN; }
  return { from: toIso(from), to: toIso(to) };
}

function minutesOf(pt: SeriesPointDto): number[] {
  const a = toMs(pt.ts)!;
  const z = Math.min(toMs(pt.to) ?? a + MIN, a + 1440 * MIN);
  const out: number[] = [];
  for (let t = a; t < z; t += MIN) out.push(t);
  return out;
}

const lowerFirst = (s: string) => s.charAt(0).toLowerCase() + s.slice(1);

function readoutText(k: SignalKey, at: string, a: SeriesPointDto | null, b: SeriesPointDto | null, pair: ReturnType<typeof comparePoints> | null) {
  const parts = [`Курсор ${at}`, `A ${pointValueText(k, a)}`];
  if (pair) {
    parts.push(`B ${pointValueText(k, b)}`);
    parts.push(pair.kind === 'suppressed' ? `разница не рассчитана: ${pair.reason}` : `разница ${pair.text}`);
  }
  return parts.join('. ');
}

function Swatch({ color, dashed, dotted }: { color: string; dashed?: boolean; dotted?: boolean }) {
  return (
    <svg width="30" height="10" aria-hidden="true" className="cb-swatch">
      <line x1="1" x2="29" y1="5" y2="5" stroke={color} strokeWidth="3" strokeDasharray={dashed ? '6 4' : dotted ? '2 3' : undefined} />
    </svg>
  );
}

function ReadCell({ side, k, pt, series, caption, color, dashed, note, gap, source, showSource }: {
  side: 'A' | 'B'; k: SignalKey; pt: SeriesPointDto | null; series: SeriesDto | undefined; caption: string; color: string; dashed?: boolean;
  note?: string; gap?: React.ReactNode; source: string; showSource?: boolean;
}) {
  const cov = coverageText(k, pt);
  return (
    <div className="cb-read" data-testid={`read-${side}`}>
      <div className="cap mono"><span className="side">{side}</span> {caption}</div>
      <div className="line">
        <Swatch color={color} dashed={dashed} />
        <span className="val" data-testid={`value-${side}`}>{pointValueText(k, pt)}</span>
        <span className="cov">{cov}</span>
      </div>
      {gap}
      {note && <div className="meta">{note}</div>}
      {showSource && pt && <div className="meta">{statLabel(k, series)} · {source} · {monitorQualityLabel(has(pt) ? pt.quality : pt.quality ?? 'missing')}{k === 'ML_EXCEED_HOURS' ? ` · ${exceedText(pt)}` : ''}{pt.modelVersion ? ` · версия ${pt.modelVersion === 'mixed' ? 'разные' : pt.modelVersion}` : ''}</div>}
    </div>
  );
}

/** «Показать значения»: keyboard-readable table in the same scope (full timestamps, A/B, Δ or reason, source, quality). */
function ValuesTable({ k, sA, sB, A, B, cursor, source, overlays }: {
  k: SignalKey; sA: SeriesDto | undefined; sB: SeriesDto | undefined; A: Range | null; B: Range | null; cursor: number | null; source: string; overlays: SeriesDto[];
}) {
  const rows = sA?.points ?? [];
  const cmp = !!(sB && A && B);
  return (
    <div id="xplot-values" className="cb-values" tabIndex={0} role="region" aria-label={`Значения «${SIGNALS[k].label}»`} data-testid="values-table">
      <table className="cb-vtable">
        <caption className="sr-only">Значения «{SIGNALS[k].label}» по интервалам</caption>
        <thead>
          <tr>
            {cmp && <th scope="col">Отсчёт</th>}
            <th scope="col">{cmp ? 'A · интервал' : 'Интервал'}</th>
            <th scope="col">{cmp ? 'A' : `${statLabel(k, sA)}`}</th>
            {overlays.map((o) => <th key={o.key} scope="col">{SIGNALS[o.key as SignalKey]?.label ?? o.key}</th>)}
            {cmp && <><th scope="col">B · интервал</th><th scope="col">B</th><th scope="col">Δ A − B или причина</th></>}
            <th scope="col">Источник</th>
            <th scope="col">Качество</th>
          </tr>
        </thead>
        <tbody>
          {rows.map((a) => {
            const b = cmp ? counterpart(a, A!, B!, sB!.points) : null;
            const pr = cmp ? comparePoints(k, a, b, { A: A!, B: B!, seriesA: sA, seriesB: sB }) : null;
            const cur = cursor !== null && toMs(a.ts)! <= cursor && cursor < (toMs(a.to) ?? 0);
            return (
              <tr key={a.ts} className={cur ? 'cur' : undefined} aria-current={cur ? 'true' : undefined}>
                {cmp && <td className="mono">{offsetClock(toMs(a.ts)! - toMs(A!.from)!)}</td>}
                <td className="mono">{bucketLabel(a)}</td>
                <td>{pointValueText(k, a)}</td>
                {overlays.map((o) => <td key={o.key}>{pointValueText(o.key as SignalKey, o.points.find((x) => x.ts === a.ts))}</td>)}
                {cmp && <>
                  <td className="mono">{b ? bucketLabel(b) : '—'}</td>
                  <td>{pointValueText(k, b)}</td>
                  <td>{pr?.kind === 'suppressed' ? pr.reason : pr?.text}</td>
                </>}
                <td>{source}</td>
                <td>{qualityCell(k, a)}{cmp ? ` / ${qualityCell(k, b)}` : ''}</td>
              </tr>
            );
          })}
        </tbody>
      </table>
      {!rows.length && <p className="hint">Нет интервалов в периоде.</p>}
    </div>
  );
}

function qualityCell(k: SignalKey, p: SeriesPointDto | null | undefined): string {
  if (!p) return '—';
  const q = p.edge ? 'неполный час на границе' : monitorQualityLabel(p.quality ?? 'missing');
  const cov = coverageText(k, p);
  return cov ? `${q} · ${cov}` : q;
}

const formatFit = (v: number | null, unit = true) => (v === null ? '—' : `${v.toFixed(2).replace('.', ',')}${unit ? '\u00a0°C' : ''}`);
