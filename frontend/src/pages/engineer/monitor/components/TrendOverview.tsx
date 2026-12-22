import { useEffect, useState } from 'react';
import { Button, Dropdown, Tooltip } from 'antd';
import { DownOutlined, SlidersOutlined, SwapOutlined } from '@ant-design/icons';
import { eqLabel } from '../../../../utils/labels';
import { durationLabel, formatWithUnit, intervalLabel, mskShortStamp, mskTime, Range } from '../format';
import { headerHint, valueHint } from '../hints';
import { GROUPS, SIGNALS, SignalKey } from '../registry';
import { restingTitle, restingValue, OVERVIEW_WINDOW } from '../series';
import type { TimeContext } from '../state';
import type { EquipmentContext, SeriesResponse } from '../types';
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

export interface TrendOverviewProps {
  equipmentId: string;
  context: EquipmentContext | null;
  plots: SignalKey[];
  revealed: SignalKey[];
  plotCount: number;
  time: TimeContext;
  range: Range | null;
  series: SeriesResponse | null;
  loading: boolean;
  error: unknown;
  onDuration: (minutes: number) => void;
  onReturnLive: () => void;
  onOpenEditor: () => void;
  /** extension point (milestone 3): open the expanded chart of one signal */
  onOpenPlot: (key: SignalKey) => void;
  /** extension point (milestone 3): period comparison; disabled when absent */
  onCompare?: () => void;
  /** extension point (milestone 3): exact period dialog; the menu offers 48 h and 7 days until then */
  onExactPeriod?: () => void;
  onRetry: () => void;
  onToTable: () => void;
}

export default function TrendOverview(p: TrendOverviewProps) {
  const viewport = useViewportWidth();
  const [gridRef, gridWidth] = useElementWidth<HTMLDivElement>();
  const [periodOpen, setPeriodOpen] = useState(false);
  useLayer(periodOpen);
  const groups = GROUPS.map((g) => ({ ...g, keys: p.plots.filter((k) => SIGNALS[k].group === g.id) })).filter((g) => g.keys.length);
  const cols = trendColumns(viewport, gridWidth || viewport, groups.length);
  const live = p.time.mode === 'live';
  const duration = p.time.mode === 'live' ? p.time.durationMinutes : p.time.liveDurationMinutes;
  const seriesOf = (k: SignalKey) => p.series?.series.find((s) => s.key === k && s.windowId === OVERVIEW_WINDOW);
  const failed = new Set((p.series?.errors ?? []).filter((e) => e.windowId === OVERVIEW_WINDOW).map((e) => e.key));
  const rated = p.context?.ratedPower;
  const single = p.plots.length === 1;
  const code = eqLabel(p.equipmentId);

  const periodItems = [
    ...PERIOD_DURATIONS.map((m) => ({ key: String(m), label: durationLabel(m), onClick: () => p.onDuration(m) })),
    ...(p.onExactPeriod ? [{ type: 'divider' as const }, { key: 'exact', label: 'Точный период…', onClick: p.onExactPeriod }] : []),
  ];

  return (
    <section className="cb-trends" id="trends" aria-labelledby="trend-title" tabIndex={-1}>
      <div className="cb-trend-head">
        <h2 className="cb-trend-title" id="trend-title" data-testid="trend-title">Параметры {code}</h2>
        <span className="cb-trend-meta" data-testid="trend-rated">
          {rated?.value != null ? formatWithUnit('RATED_POWER_MVA', rated.value) : '—'}
          <SourceHint name="Номинальная мощность"
            lines={valueHint('RATED_POWER_MVA', rated ? { value: rated.value, source: rated.source, effectiveFrom: rated.effectiveFrom } : null)} />
        </span>
        <span className="cb-trend-meta sep mono">
          {p.range ? (live ? `До ${mskShortStamp(p.range.to)}` : `${intervalLabel(p.range.from, p.range.to)}`) : 'Нет времени модели'}
        </span>
        <div className="cb-trend-tools">
          <Button icon={<SlidersOutlined aria-hidden />} onClick={p.onOpenEditor} data-testid="open-plots">Параметры · {p.plotCount}/18</Button>
          <div className="cb-dur" role="group" aria-label="Длительность">
            {OVERVIEW_DURATIONS.map((m) => (
              <button key={m} type="button" aria-pressed={live && duration === m} onClick={() => p.onDuration(m)}>{durationLabel(m)}</button>
            ))}
          </div>
          <Dropdown trigger={['click']} open={periodOpen} onOpenChange={setPeriodOpen}
            menu={{ items: periodItems, selectable: true, selectedKeys: live && PERIOD_DURATIONS.includes(duration) ? [String(duration)] : [] }}>
            <Button aria-haspopup="menu">
              {live && PERIOD_DURATIONS.includes(duration) ? durationLabel(duration) : 'Период'} <DownOutlined aria-hidden />
            </Button>
          </Dropdown>
          <Tooltip title={p.onCompare ? undefined : 'Сравнение периодов откроется в развёрнутом графике'}>
            <span>
              <Button icon={<SwapOutlined aria-hidden />} disabled={!p.onCompare} onClick={p.onCompare}>Сравнить</Button>
            </span>
          </Tooltip>
        </div>
      </div>
      {!live && p.range && (
        <div className="cb-history" role="status">
          <span className="tag">История</span>
          <span className="mono">{intervalLabel(p.range.from, p.range.to)}</span>
          <span>Таблица и предупреждения остаются текущими.</span>
          <button type="button" className="link-btn" onClick={p.onReturnLive}>К текущим данным</button>
        </div>
      )}
      {p.revealed.length > 0 && (
        <div className="cb-history">Показан временно: {p.revealed.map((k) => SIGNALS[k].label).join(', ')} — вид не изменён.</div>
      )}
      {p.error != null && (
        <div className="cb-series-error" role="alert">Не удалось загрузить графики. <button type="button" className="link-btn" onClick={p.onRetry}>Повторить</button></div>
      )}
      {p.context?.lastSampleTs && p.range && Date.parse(p.context.lastSampleTs) + 60_000 < Date.parse(p.range.to) - 120_000 && (
        <div className="cb-history">Последний отсчёт {code}: {mskTime(p.context.lastSampleTs)} МСК — справа на графиках нет данных.</div>
      )}
      {!p.range && <div className="cb-history">Нет времени модели: текущие показания недоступны.</div>}
      <div ref={gridRef} className={single ? 'cb-single' : 'cb-groups'} style={single ? undefined : { gridTemplateColumns: `repeat(${cols}, minmax(0, 1fr))` }}>
        {groups.map((g) => (
          <div className="cb-group" key={g.id}>
            <h3>{g.label}</h3>
            <ul>
              {g.keys.map((k) => {
                const s = seriesOf(k);
                const rv = restingValue(k, s);
                const d = SIGNALS[k];
                const [num, unit] = splitUnit(rv.text, k);
                return (
                  <li key={k} className="cb-plot" data-testid={`plot-${k}`} style={single ? { gridTemplateColumns: '180px 1fr 120px', minHeight: 240 } : undefined}>
                    <span className="cb-plot-name">
                      <span className="nm">{d.label}</span>
                      <SourceHint name={d.label} lines={headerHint(k, { modelTo: p.range?.to })} />
                      {p.revealed.includes(k) && <span className="tmp">временно</span>}
                    </span>
                    <button type="button" className="cb-plot-open" onClick={() => p.onOpenPlot(k)} aria-label={`Открыть график ${d.label}. ${restingTitle(k, rv, s)}`}
                      style={single ? { height: 230 } : undefined}>
                      {p.range && !failed.has(k) && (p.loading && !s ? <span className="cb-skeleton" style={{ width: '90%' }} />
                        : <Sparkline k={k} series={s} range={p.range} height={single ? 230 : 32} axes={single} />)}
                      {failed.has(k) && <span className="cb-plot-val"><span className="gap">Не удалось загрузить</span></span>}
                    </button>
                    <span className="cb-plot-val" title={restingTitle(k, rv, s)}>
                      {p.loading && !s ? <span className="cb-skeleton" style={{ width: 50 }} /> : <>
                        {num}{unit && <span className="unit">{'\u00a0'}{unit}</span>}
                        {rv.gapAtEnd && rv.at && <span className="gap" aria-label="в конце периода нет данных">·</span>}
                      </>}
                    </span>
                  </li>
                );
              })}
            </ul>
            {p.range && !single && (
              <div className="cb-ticks" aria-hidden="true"><span /><span className="t">{axisLabels(p.range).map((t, i) => <span key={i}>{t}</span>)}</span><span /></div>
            )}
          </div>
        ))}
      </div>
      <div className="cb-skip"><button type="button" className="link-btn" onClick={p.onToTable}>К таблице</button></div>
    </section>
  );
}

function splitUnit(text: string, k: SignalKey): [string, string] {
  const unit = SIGNALS[k].unitText;
  if (unit && text.endsWith('\u00a0' + unit)) return [text.slice(0, -unit.length - 1), unit];
  return [text, ''];
}

function axisLabels(r: Range) {
  const a = Date.parse(r.from);
  const b = Date.parse(r.to);
  return [a, (a + b) / 2, b].map((t) => mskTime(t));
}
