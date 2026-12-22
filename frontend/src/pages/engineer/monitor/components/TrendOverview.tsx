import { useEffect, useState } from 'react';
import { Button, Dropdown, Tooltip } from 'antd';
import { ClockCircleOutlined, DownOutlined, LeftOutlined, RightOutlined, SlidersOutlined } from '@ant-design/icons';
import { moscowTime } from '../../../../utils/format';
import { eqLabel } from '../../../../utils/labels';
import { pointAt, pointValueText } from '../compare';
import { durationLabel, formatWithUnit, intervalLabel, mskDateTime, mskShortStamp, mskTime, Range, toMs } from '../format';
import { headerHint, valueHint } from '../hints';
import { GROUPS, SIGNALS, SignalKey } from '../registry';
import { findError, findSeries, PlotSource, restingTitle, restingValue, SeriesPairLike, seriesErrorText } from '../series';
import type { CompareSpec, CursorPin, LocalOverride, TimeContext } from '../state';
import { Bounds, COMPARE_LABELS, hourlyUnavailable, isHourly } from '../time';
import type { EquipmentContext, SeriesResponse } from '../types';
import type { TimeActions } from '../useTimeActions';
import CompareMenu from './CompareMenu';
import { MomentDialog, PeriodDialog } from './PeriodDialog';
import Sparkline, { useElementWidth } from './Sparkline';
import SourceHint from './SourceHint';
import { useLayer } from './layers';

export const OVERVIEW_DURATIONS = [360, 720, 1440];
export const PERIOD_DURATIONS = [2880, 10080];

function useViewportWidth() {
  const [w, setW] = useState(() => (typeof window === 'undefined' ? 1440 : window.innerWidth));
  useEffect(() => {
    const on = () => setW(window.innerWidth);
    window.addEventListener('resize', on);
    return () => window.removeEventListener('resize', on);
  }, []);
  return w;
}

/** 3 columns at ≥ 1280 px if each stays ≥ 340 px, 2 at 900–1279 px, 1 below; never more than visible groups. */
export function trendColumns(viewport: number, container: number, groups: number, gap = 56): number {
  let cols = 1;
  if (viewport >= 1280 && (container - 2 * gap) / 3 >= 340) cols = 3;
  else if (viewport >= 900) cols = 2;
  return Math.max(1, Math.min(cols, groups));
}

/** «1 графика», «2 графиков», «21 графика» (genitive after «у»). */
export const chartsGen = (n: number) => `${n} ${n % 10 === 1 && n % 100 !== 11 ? 'графика' : 'графиков'}`;

export interface TrendOverviewProps {
  equipmentId: string;
  context: EquipmentContext | null;
  plots: SignalKey[];
  revealed: SignalKey[];
  plotCount: number;
  time: TimeContext;
  /** window of the linked charts (frozen while the cursor is pinned) */
  range: Range | null;
  compare: CompareSpec | null;
  compareRange: Range | null;
  sources: Partial<Record<SignalKey, PlotSource>>;
  overrides: Partial<Record<SignalKey, LocalOverride>>;
  pin: CursorPin | null;
  series: SeriesResponse | null;
  loading: boolean;
  error: unknown;
  retrying: string[];
  bounds: Bounds;
  soloActive: boolean;
  actions: TimeActions;
  onReturnLive: () => void;
  onReturnAllLive: () => void;
  onSyncAll: () => void;
  onRestoreSet: () => void;
  onOpenEditor: () => void;
  onOpenPlot: (key: SignalKey) => void;
  onRetry: () => void;
  onRetrySeries: (pairs: SeriesPairLike[]) => void;
  onToTable: () => void;
}

export default function TrendOverview(p: TrendOverviewProps) {
  const viewport = useViewportWidth();
  const [gridRef, gridWidth] = useElementWidth<HTMLDivElement>();
  const [periodOpen, setPeriodOpen] = useState(false);
  const [dialog, setDialog] = useState<null | 'period' | 'moment'>(null);
  const [hover, setHover] = useState<number | null>(null);
  useLayer(periodOpen);
  const groups = GROUPS.map((g) => ({ ...g, keys: p.plots.filter((k) => SIGNALS[k].group === g.id) })).filter((g) => g.keys.length);
  const cols = trendColumns(viewport, gridWidth || viewport, groups.length);
  const live = p.time.mode === 'live';
  const duration = p.time.mode === 'live' ? p.time.durationMinutes : p.time.liveDurationMinutes;
  const rated = p.context?.ratedPower;
  const single = p.plots.length === 1;
  const code = eqLabel(p.equipmentId);
  const a = p.actions;
  const overridden = p.plots.filter((k) => p.overrides[k]);
  const pinT = p.pin ? toMs(p.pin.ts) : null;
  const linkedCursor = pinT ?? hover;
  const failedPairs = (p.series?.errors ?? []).map((e) => ({ windowId: e.windowId, key: e.key }));
  const linkedKeys = p.plots.filter((k) => !p.overrides[k]);
  const noData = !p.loading && !!p.series && !live && linkedKeys.length > 0
    && linkedKeys.every((k) => !(findSeries(p.series, p.sources[k]?.a, k)?.points ?? []).some((x) => x.value !== null && x.value !== undefined));

  const periodItems = [
    ...PERIOD_DURATIONS.map((m) => ({ key: String(m), label: durationLabel(m), onClick: () => a.applyPeriod(null, { mode: 'live', durationMinutes: m }) })),
    { type: 'divider' as const },
    { key: 'exact', label: 'Точный период…', onClick: () => setDialog('period') },
    { key: 'moment', label: 'Перейти к моменту…', onClick: () => setDialog('moment') },
  ];
  const unavailableOf = (k: SignalKey, r: Range): Range[] => {
    const ext = p.context?.extents;
    if (!ext || !Object.keys(ext).length) return [];
    const e = ext[k];
    if (!e) return [r];
    const out: Range[] = [];
    if (toMs(r.from)! < toMs(e.from)!) out.push({ from: r.from, to: e.from });
    if (toMs(e.to)! < toMs(r.to)!) out.push({ from: e.to, to: r.to });
    return out;
  };
  const caption = !p.range ? '' : pinT !== null ? `на ${mskTime(pinT)} МСК` : hover !== null ? `по курсору ${mskTime(hover)}` : live ? '' : 'на конец периода';

  return (
    <section className="cb-trends" id="trends" aria-labelledby="trend-title" tabIndex={-1}>
      <div className="cb-trend-head">
        <h2 className="cb-trend-title" id="trend-title" data-testid="trend-title">Параметры {code}</h2>
        <span className="cb-trend-meta" data-testid="trend-rated">
          {rated?.value != null ? formatWithUnit('RATED_POWER_MVA', rated.value) : '—'}
          <SourceHint name="Номинальная мощность"
            lines={valueHint('RATED_POWER_MVA', rated ? { value: rated.value, source: rated.source, effectiveFrom: rated.effectiveFrom } : null)} />
        </span>
        <span className="cb-trend-meta sep mono" data-testid="trend-interval" title={p.range ? `${mskDateTime(p.range.from)} – ${mskDateTime(p.range.to)}` : undefined}>
          {p.range ? (live && !p.pin ? `До ${mskShortStamp(p.range.to)}` : `${intervalLabel(p.range.from, p.range.to)}`) : 'Нет времени модели'}
        </span>
        <div className="cb-trend-tools">
          <Button icon={<SlidersOutlined aria-hidden />} onClick={p.onOpenEditor} data-testid="open-plots">Параметры · {p.plotCount}/18</Button>
          <Tooltip title={a.canNavigate(null, -1) ? 'Назад на один период' : 'Раньше данных нет'}>
            <Button className="cb-nav" icon={<LeftOutlined aria-hidden />} aria-label="Назад на один период" data-testid="nav-back"
              disabled={!a.canNavigate(null, -1)} onClick={() => a.navigate(null, -1)} />
          </Tooltip>
          <div className="cb-dur" role="group" aria-label="Длительность">
            {OVERVIEW_DURATIONS.map((m) => (
              <button key={m} type="button" aria-pressed={live && duration === m} onClick={() => a.applyPeriod(null, { mode: 'live', durationMinutes: m })}>{durationLabel(m)}</button>
            ))}
          </div>
          <Dropdown trigger={['click']} open={periodOpen} onOpenChange={setPeriodOpen}
            menu={{ items: periodItems, selectable: true, selectedKeys: live && PERIOD_DURATIONS.includes(duration) ? [String(duration)] : [] }}>
            <Button aria-haspopup="menu" data-testid="period-menu">
              {live && PERIOD_DURATIONS.includes(duration) ? durationLabel(duration) : 'Период'} <DownOutlined aria-hidden />
            </Button>
          </Dropdown>
          <Tooltip title={a.canNavigate(null, 1) ? 'Вперёд на один период' : 'Дальше будущее время модели'}>
            <Button className="cb-nav" icon={<RightOutlined aria-hidden />} aria-label="Вперёд на один период" data-testid="nav-forward"
              disabled={!a.canNavigate(null, 1)} onClick={() => a.navigate(null, 1)} />
          </Tooltip>
          <CompareMenu value={p.compare} A={p.range} bounds={p.bounds} onChange={(s) => a.setCompare(null, s)} />
        </div>
      </div>

      {!live && p.range && (
        <div className="cb-history" role="status" data-testid="history">
          <span className="tag">История</span>
          <span className="mono">{mskDateTime(p.range.from)} – {mskDateTime(p.range.to)}</span>
          <span>Таблица и предупреждения остаются текущими.</span>
          <button type="button" className="link-btn" onClick={p.onReturnLive}>К текущим данным</button>
        </div>
      )}
      {p.pin && (
        <div className="cb-history" role="status" data-testid="overview-pin">
          <ClockCircleOutlined aria-hidden /> <strong>Курсор закреплён</strong>
          <span className="mono">{mskDateTime(p.pin.ts)}</span>
          <span>Значения на момент курсора; окно графиков не сдвигается.</span>
          <button type="button" className="link-btn" onClick={() => a.pin(null, null)}>Открепить (Esc)</button>
        </div>
      )}
      {overridden.length > 0 && (
        <div className="cb-history" role="status" data-testid="overrides-note">
          <ClockCircleOutlined aria-hidden /> <span>Свой период у {chartsGen(overridden.length)}</span>
          <span aria-hidden="true">·</span>
          <button type="button" className="link-btn" onClick={p.onSyncAll} data-testid="sync-all">Синхронизировать все</button>
          <button type="button" className="link-btn" onClick={p.onReturnAllLive} data-testid="all-live">Все графики к текущим данным</button>
        </div>
      )}
      {p.compare && p.range && p.compareRange && (
        <div className="cb-compare-key" data-testid="compare-key">
          <span><svg width="26" height="8" aria-hidden="true"><line x1="1" x2="25" y1="4" y2="4" stroke="#215bcd" strokeWidth="2.5" /></svg>
            A <span className="mono">{mskDateTime(p.range.from)} – {mskDateTime(p.range.to)}</span></span>
          <span><svg width="26" height="8" aria-hidden="true"><line x1="1" x2="25" y1="4" y2="4" stroke="#855791" strokeWidth="2.5" strokeDasharray="5 3" /></svg>
            B · {COMPARE_LABELS[p.compare.preset]} <span className="mono">{mskDateTime(p.compareRange.from)} – {mskDateTime(p.compareRange.to)}</span></span>
          <button type="button" className="link-btn" onClick={() => a.setCompare(null, null)}>Убрать сравнение</button>
        </div>
      )}
      {p.soloActive && (
        <div className="cb-history" role="status">Показан один график. <button type="button" className="link-btn" onClick={p.onRestoreSet} data-testid="restore-set">Вернуть набор</button></div>
      )}
      {p.revealed.length > 0 && (
        <div className="cb-history">Показан временно: {p.revealed.map((k) => SIGNALS[k].label).join(', ')} — вид не изменён.</div>
      )}
      {p.error != null && (
        <div className="cb-series-error" role="alert">Не удалось загрузить графики. {seriesErrorText(p.error)} <button type="button" className="link-btn" onClick={p.onRetry}>Повторить</button></div>
      )}
      {failedPairs.length > 1 && (
        <div className="cb-series-error" role="status">Не удалось загрузить {chartsWord(new Set(failedPairs.map((x) => x.key)).size)}.{' '}
          <button type="button" className="link-btn" disabled={p.retrying.length > 0} onClick={() => p.onRetrySeries(failedPairs)}>Повторить все</button></div>
      )}
      {noData && p.range && (
        <div className="cb-history" role="status" data-testid="no-data">Нет данных за {mskDateTime(p.range.from)} – {mskDateTime(p.range.to)}.{' '}
          <button type="button" className="link-btn" onClick={p.onReturnLive}>К последним данным</button></div>
      )}
      {p.context?.lastSampleTs && p.range && live && Date.parse(p.context.lastSampleTs) + 60_000 < Date.parse(p.range.to) - 120_000 && (
        <div className="cb-history">Последний отсчёт {code}: {mskTime(p.context.lastSampleTs)} МСК — справа на графиках нет данных.</div>
      )}
      {!p.range && <div className="cb-history">Нет времени модели: текущие показания недоступны. Выберите точный период в меню «Период».</div>}
      <div ref={gridRef} className={single ? 'cb-single' : 'cb-groups'} style={single ? undefined : { gridTemplateColumns: `repeat(${cols}, minmax(0, 1fr))` }}>
        {groups.map((g) => (
          <div className="cb-group" key={g.id}>
            <h3>{g.label}{caption && <span className="cap">{caption}</span>}</h3>
            <ul>
              {g.keys.map((k) => {
                const src = p.sources[k];
                const local = p.overrides[k];
                const r = src?.range ?? (local ? null : p.range);
                const s = findSeries(p.series, src?.a, k);
                const sb = findSeries(p.series, src?.b, k);
                const err = findError(p.series, src?.a, k) ?? findError(p.series, src?.b, k);
                const pairs = err ? [{ windowId: err.windowId, key: k }] : [];
                const busy = p.retrying.some((x) => x.endsWith(`:${k}`));
                const cur = local ? null : linkedCursor;
                const atCursor = cur !== null ? pointAt(s, cur) : null;
                const rv = restingValue(k, s);
                const d = SIGNALS[k];
                const shortHourly = isHourly(k) && hourlyUnavailable(r);
                const text = shortHourly ? 'нет часа' : cur !== null ? pointValueText(k, atCursor) : rv.text;
                const [num, unit] = splitUnit(text, k);
                const title = shortHourly ? `${d.label}: почасовые данные недоступны — период короче часа модели`
                  : cur !== null ? `${d.label}: ${text} · ${atCursor ? intervalLabel(atCursor.ts, atCursor.to) : 'нет интервала'}` : restingTitle(k, rv, s);
                return [
                  <li key={k} className={`cb-plot${local ? ' local' : ''}`} data-testid={`plot-${k}`} style={single ? { gridTemplateColumns: '180px 1fr 120px', minHeight: 240 } : undefined}>
                    <span className="cb-plot-name">
                      {local && <ClockCircleOutlined className="clock" aria-label="Свой период" />}
                      <span className="nm">{d.label}</span>
                      <SourceHint name={d.label} lines={headerHint(k, { modelTo: r?.to })} />
                      {p.revealed.includes(k) && <span className="tmp">временно</span>}
                    </span>
                    {err ? (
                      <span className="cb-plot-failed" data-testid={`failed-${k}`}>
                        <span>Не удалось загрузить</span>
                        <button type="button" className="link-btn" disabled={busy} onClick={() => p.onRetrySeries(pairs)} aria-label={`Повторить загрузку «${d.label}»`}>Повторить</button>
                      </span>
                    ) : (
                      <button type="button" className="cb-plot-open" onClick={() => p.onOpenPlot(k)} aria-label={`Открыть график ${d.label}. ${title}`}
                        style={single ? { height: 230 } : undefined}>
                        {r && (p.loading && !s ? <span className="cb-skeleton" style={{ width: '90%' }} />
                          : <Sparkline k={k} series={s} range={r} height={single ? 230 : 32} axes={single}
                            compare={src?.compare && sb ? { series: sb, range: src.compare } : null}
                            cursor={cur} onCursor={local ? undefined : setHover} unavailable={unavailableOf(k, r)} />)}
                      </button>
                    )}
                    <span className="cb-plot-val" title={title} data-testid={`val-${k}`}>
                      {p.loading && !s && !err ? <span className="cb-skeleton" style={{ width: 50 }} /> : err ? <span className="gap">—</span> : <>
                        {num}{unit && <span className="unit">{'\u00a0'}{unit}</span>}
                        {cur === null && rv.gapAtEnd && rv.at && <span className="gap" aria-label="в конце периода нет данных">·</span>}
                      </>}
                    </span>
                  </li>,
                  local && r ? (
                    <li key={`${k}-local`} className="cb-local" data-testid={`local-${k}`}>
                      <span className="what">
                        <span className="lbl"><ClockCircleOutlined aria-hidden /> Свой период</span>
                        <span className="when mono">{local.time.mode === 'live' ? `последние ${durationLabel(local.time.durationMinutes)}, ` : ''}{periodText(r)}</span>
                      </span>
                      <span className="ticks mono" aria-hidden="true">{axisLabels(r).map((t, i) => <span key={i}>{t}</span>)}</span>
                      <button type="button" className="link-btn" onClick={() => a.relink(k)} data-testid={`relink-${k}`}>Как у всех</button>
                    </li>
                  ) : null,
                ];
              })}
            </ul>
            {p.range && !single && g.keys.some((k) => !p.overrides[k]) && (
              <div className="cb-ticks" aria-hidden="true"><span /><span className="t">{axisLabels(p.range).map((t, i) => <span key={i}>{t}</span>)}</span><span /></div>
            )}
          </div>
        ))}
      </div>
      <div className="cb-skip"><button type="button" className="link-btn" onClick={p.onToTable}>К таблице</button></div>

      <PeriodDialog open={dialog === 'period'} title="Период связанных графиков" initial={p.time} current={p.range} bounds={p.bounds}
        note={overridden.length ? `Графики со своим периодом (${overridden.map((k) => SIGNALS[k].label).join(', ')}) не изменятся.` : undefined}
        onCancel={() => setDialog(null)} onApply={(t) => { if (a.applyPeriod(null, t)) setDialog(null); }} />
      <MomentDialog open={dialog === 'moment'} bounds={p.bounds} initial={p.range ? toMs(p.range.to)! - 60_000 : null}
        onCancel={() => setDialog(null)} onApply={(ms) => { a.jumpTo(null, ms); setDialog(null); }} />
    </section>
  );
}

const chartsWord = (n: number) => `${n} ${n % 10 === 1 && n % 100 !== 11 ? 'график' : n % 10 >= 2 && n % 10 <= 4 && (n % 100 < 12 || n % 100 > 14) ? 'графика' : 'графиков'}`;

function splitUnit(text: string, k: SignalKey): [string, string] {
  const unit = SIGNALS[k].unitText;
  if (unit && text.endsWith('\u00a0' + unit)) return [text.slice(0, -unit.length - 1), unit];
  return [text, ''];
}

/** «10.07.2026 06:00–12:00 МСК», or both dates when the period crosses MSK midnight. */
export function periodText(r: Range): string {
  const a = toMs(r.from)!;
  const b = toMs(r.to)!;
  const d = (t: number) => moscowTime(t).format('DD.MM.YYYY');
  const endDay = moscowTime(b).format('HH:mm') === '00:00' ? d(b - 60_000) : d(b);
  return endDay === d(a) ? `${d(a)} ${mskTime(a)}–${mskTime(b)} МСК` : `${mskDateTime(a).replace(' МСК', '')} – ${mskDateTime(b)}`;
}

function axisLabels(r: Range) {
  const a = Date.parse(r.from);
  const b = Date.parse(r.to);
  const days = b - a > 86_400_000;
  return [a, (a + b) / 2, b].map((t) => (days ? mskShortStamp(t).replace(' МСК', '') : mskTime(t)));
}
