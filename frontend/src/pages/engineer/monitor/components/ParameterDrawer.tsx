import { DragEvent, useEffect, useRef, useState } from 'react';
import { Button, Checkbox, Drawer, Input, Segmented, Select } from 'antd';
import { ArrowDownOutlined, ArrowUpOutlined, CloseOutlined, DownOutlined, HolderOutlined, LockOutlined, RightOutlined, SearchOutlined } from '@ant-design/icons';
import { eqLabel, MONITOR_SOURCE_SHORT } from '../../../../utils/labels';
import { headerHint } from '../hints';
import {
  ALL_PLOTS, COLUMN_KEYS, ColumnKey, columnHeader, DEFAULT_COLUMNS, GROUPS, GroupId, matchesSignal, normalizePlotOrder,
  SIGNALS, SignalKey, SOURCE_FILTERS,
} from '../registry';
import { SortKey, sortFieldLabel } from '../sorting';
import SourceHint from './SourceHint';

export type EditorTab = 'plots' | 'columns';
export interface Draft { plots: SignalKey[]; columns: ColumnKey[] }

export function plural(n: number, one: string, few: string, many: string) {
  const m10 = n % 10;
  const m100 = n % 100;
  if (m10 === 1 && m100 !== 11) return one;
  if (m10 >= 2 && m10 <= 4 && (m100 < 12 || m100 > 14)) return few;
  return many;
}

export interface ParameterDrawerProps {
  open: boolean;
  tab: EditorTab;
  onTab: (t: EditorTab) => void;
  value: Draft;
  sort: SortKey[];
  /** keys of plots with a local period (milestone 3); hiding one removes its override on Apply */
  overridden: SignalKey[];
  equipmentId: string | null;
  /** per-key extents of the selected unit; null marks a signal without data */
  extents?: Record<string, { from: string; to: string } | null>;
  onApply: (d: Draft) => void;
  onClose: () => void;
}

type Item = { key: ColumnKey; group: GroupId | 'passport' };
const COLUMN_GROUPS: { id: GroupId | 'passport'; label: string }[] = [{ id: 'passport', label: 'Паспорт' }, ...GROUPS];

/** One editor for «Графики» and «Столбцы» with a single draft (SEL-01). */
export default function ParameterDrawer(p: ParameterDrawerProps) {
  const [draft, setDraft] = useState<Draft>(p.value);
  const [query, setQuery] = useState('');
  const [source, setSource] = useState<string>('all');
  const [collapsed, setCollapsed] = useState<string[]>([]);
  const [narrowView, setNarrowView] = useState<'list' | 'selected'>('list');
  const [dragKey, setDragKey] = useState<ColumnKey | null>(null);
  const [overKey, setOverKey] = useState<ColumnKey | null>(null);
  const [viewport, setViewport] = useState(() => window.innerWidth);
  const opener = useRef<Element | null>(null);

  useEffect(() => {
    if (p.open) {
      opener.current = document.activeElement;
      setDraft(p.value);
      setQuery('');
      setSource('all');
      setNarrowView('list');
    }
    // the draft is taken once per opening; no refetch while editing
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [p.open]);
  useEffect(() => {
    const on = () => setViewport(window.innerWidth);
    window.addEventListener('resize', on);
    return () => window.removeEventListener('resize', on);
  }, []);
  useEffect(() => {
    setQuery('');
    setSource('all');
  }, [p.tab]);

  const narrow = viewport < 768;
  const isPlots = p.tab === 'plots';
  const selected: ColumnKey[] = isPlots ? draft.plots : draft.columns;
  const universe: Item[] = isPlots
    ? ALL_PLOTS.map((k) => ({ key: k, group: SIGNALS[k].group }))
    : COLUMN_KEYS.map((k) => ({ key: k, group: SIGNALS[k].group }));
  const sourceOk = (k: ColumnKey) => source === 'all' || SOURCE_FILTERS.find((f) => f.value === source)!.sources.includes(SIGNALS[k].source);
  const filtering = !!query.trim() || source !== 'all';
  const found = universe.filter((i) => matchesSignal(i.key, query) && sourceOk(i.key));
  const groups = isPlots ? GROUPS : COLUMN_GROUPS;

  const setSelected = (keys: ColumnKey[]) =>
    setDraft((d) => (isPlots ? { ...d, plots: normalizePlotOrder(keys as SignalKey[]) } : { ...d, columns: keys.filter((k, i) => keys.indexOf(k) === i) }));
  const toggle = (k: ColumnKey, on: boolean) => setSelected(on ? [...selected, k] : selected.filter((x) => x !== k));
  const setMany = (keys: ColumnKey[], on: boolean) => setSelected(on ? [...selected, ...keys.filter((k) => !selected.includes(k))] : selected.filter((k) => !keys.includes(k)));

  const move = (from: number, to: number) => {
    if (to < 0 || to >= selected.length || from === to) return;
    if (isPlots && SIGNALS[selected[from]].group !== SIGNALS[selected[to]].group) return;
    const next = [...selected];
    const [x] = next.splice(from, 1);
    next.splice(to, 0, x);
    setSelected(next);
  };
  const canMove = (i: number, dir: -1 | 1) => {
    const j = i + dir;
    if (j < 0 || j >= selected.length) return false;
    return !isPlots || SIGNALS[selected[i]].group === SIGNALS[selected[j]].group;
  };

  // footer disclosures
  const hiddenSorted = p.sort.filter((k) => k.key !== 'equipment' && k.key !== 'status' && !draft.columns.includes(k.key as ColumnKey));
  const promoted = hiddenSorted.length && hiddenSorted[0] === p.sort[0] && p.sort[1] && !hiddenSorted.includes(p.sort[1]) ? p.sort[1] : null;
  const droppedOverrides = p.overridden.filter((k) => !draft.plots.includes(k));
  const noPlots = draft.plots.length === 0;
  const optionalCount = draft.columns.length;

  const close = () => p.onClose();
  const apply = () => {
    if (noPlots) return;
    p.onApply(draft);
  };
  const reset = () => setDraft((d) => (isPlots ? { ...d, plots: [...ALL_PLOTS] } : { ...d, columns: [...DEFAULT_COLUMNS] }));

  const onDragStart = (k: ColumnKey) => (e: DragEvent) => {
    setDragKey(k);
    e.dataTransfer.effectAllowed = 'move';
    e.dataTransfer.setData('text/plain', k);
  };
  const onDragOver = (k: ColumnKey) => (e: DragEvent) => {
    if (!dragKey || (isPlots && SIGNALS[dragKey].group !== SIGNALS[k].group)) return;
    e.preventDefault();
    setOverKey(k);
  };
  const onDrop = (k: ColumnKey) => (e: DragEvent) => {
    e.preventDefault();
    if (dragKey) move(selected.indexOf(dragKey), selected.indexOf(k));
    setDragKey(null);
    setOverKey(null);
  };

  const listPane = (
    <div className="cb-pane">
      <div className="cb-find">
        <Input prefix={<SearchOutlined aria-hidden />} allowClear placeholder="Найти по названию или коду" value={query}
          onChange={(e) => setQuery(e.target.value)} aria-label="Найти параметр по названию, коду или синониму" />
        <Select value={source} onChange={setSource} aria-label="Источник" popupMatchSelectWidth={false}
          options={[{ value: 'all', label: 'Источник' }, ...SOURCE_FILTERS.filter((f) => isPlots ? f.value !== 'passport' : true).map((f) => ({ value: f.value, label: f.label }))]} />
      </div>
      <div className="cb-bulk">
        {filtering ? (
          <>
            <button type="button" className="link-btn" disabled={!found.length} onClick={() => setMany(found.map((i) => i.key), true)}>Выбрать найденные ({found.length})</button>
            <button type="button" className="link-btn" disabled={!found.some((i) => selected.includes(i.key))} onClick={() => setMany(found.map((i) => i.key), false)}>Снять найденные</button>
            <button type="button" className="link-btn" onClick={() => { setQuery(''); setSource('all'); }}>Очистить поиск</button>
          </>
        ) : (
          <>
            <button type="button" className="link-btn" onClick={() => setMany(universe.map((i) => i.key), true)}>Выбрать все {universe.length}</button>
            <button type="button" className="link-btn" onClick={() => setSelected([])}>Снять выбор</button>
          </>
        )}
      </div>
      {!isPlots && <p className="hint"><LockOutlined aria-hidden /> «Оборудование» и «Состояние» показываются всегда.</p>}
      {filtering && !found.length && <p className="hint">Ничего не найдено. Проверьте запрос или очистите поиск.</p>}
      {groups.map((g) => {
        const items = found.filter((i) => i.group === g.id);
        if (!items.length) return null;
        const all = universe.filter((i) => i.group === g.id);
        const on = all.filter((i) => selected.includes(i.key)).length;
        const onFound = items.filter((i) => selected.includes(i.key)).length;
        const isCollapsed = collapsed.includes(g.id) && !filtering;
        return (
          <div className="cb-groupbox" key={g.id} role="group" aria-label={g.label}>
            <div className="cb-grouphead">
              <Checkbox checked={onFound === items.length} indeterminate={onFound > 0 && onFound < items.length}
                onChange={(e) => setMany(items.map((i) => i.key), e.target.checked)}>{g.label}</Checkbox>
              <span className="cnt">{on} из {all.length}</span>
              <button type="button" className="toggle" aria-expanded={!isCollapsed} aria-label={`${isCollapsed ? 'Развернуть' : 'Свернуть'} группу ${g.label}`}
                onClick={() => setCollapsed((c) => (c.includes(g.id) ? c.filter((x) => x !== g.id) : [...c, g.id]))}>
                {isCollapsed ? <RightOutlined aria-hidden /> : <DownOutlined aria-hidden />}
              </button>
            </div>
            {!isCollapsed && items.map((i) => {
              const d = SIGNALS[i.key];
              const noData = p.extents && p.extents[i.key] === null;
              return (
                <div className="cb-option" key={i.key} data-testid={`opt-${i.key}`}>
                  <Checkbox checked={selected.includes(i.key)} onChange={(e) => toggle(i.key, e.target.checked)}>{isPlots ? d.label : columnHeader(i.key)}</Checkbox>
                  <SourceHint name={d.label} lines={headerHint(i.key)} />
                  {noData && <span className="nocov">нет данных у {eqLabel(p.equipmentId)}</span>}
                  <span className="src">{MONITOR_SOURCE_SHORT[d.source]}</span>
                </div>
              );
            })}
          </div>
        );
      })}
    </div>
  );

  const orderRow = (k: ColumnKey, i: number) => {
    const name = isPlots ? SIGNALS[k].label : columnHeader(k);
    return (
      <li key={k} draggable onDragStart={onDragStart(k)} onDragOver={onDragOver(k)} onDrop={onDrop(k)}
        onDragEnd={() => { setDragKey(null); setOverKey(null); }} className={overKey === k && dragKey !== k ? 'drag-over' : undefined}
        data-testid={`order-${k}`}>
        <span className="handle" aria-hidden="true"><HolderOutlined aria-hidden /></span>
        <span className="nm">{name}{isPlots && <span className="grp">{GROUPS.find((g) => g.id === SIGNALS[k].group)?.label}</span>}</span>
        <button type="button" className="ibtn" aria-label={`Переместить «${name}» выше`} disabled={!canMove(i, -1)} onClick={() => move(i, i - 1)}><ArrowUpOutlined aria-hidden /></button>
        <button type="button" className="ibtn" aria-label={`Переместить «${name}» ниже`} disabled={!canMove(i, 1)} onClick={() => move(i, i + 1)}><ArrowDownOutlined aria-hidden /></button>
        <button type="button" className="ibtn" aria-label={`Убрать «${name}»`} onClick={() => toggle(k, false)}><CloseOutlined aria-hidden /></button>
      </li>
    );
  };

  const orderPane = (
    <div className="cb-pane" aria-label="Выбрано">
      <h3>{isPlots ? 'Порядок графиков' : 'Порядок столбцов'}</h3>
      <p className="hint">Перетаскивайте строки или меняйте порядок стрелками.</p>
      <ul className="cb-order" aria-label={isPlots ? 'Выбранные графики' : 'Выбранные столбцы'}>
        {!isPlots && <li className="locked"><span className="handle"><LockOutlined aria-hidden /></span><span className="nm">Оборудование</span></li>}
        {selected.map(orderRow)}
        {!isPlots && <li className="locked"><span className="handle"><LockOutlined aria-hidden /></span><span className="nm">Состояние</span></li>}
      </ul>
      {isPlots && !noPlots && <p className="hint" style={{ marginTop: 16 }}>В обзоре параметры остаются в своих группах. Порядок внутри группы задаётся здесь.</p>}
      {isPlots && noPlots && <p className="hint" style={{ marginTop: 16 }}>Не выбран ни один график.</p>}
      {!isPlots && !selected.length && <p className="hint" style={{ marginTop: 16 }}>Дополнительные столбцы не выбраны.</p>}
    </div>
  );

  const footer = (
    <div className="cb-editor-foot">
      <button type="button" className="link-btn" onClick={reset}>Вернуть стандартные</button>
      {noPlots ? <span className="err" role="alert">Выберите хотя бы один график</span>
        : hiddenSorted.length ? (
          <span className="warn" role="status">
            Столбец «{sortFieldLabel(hiddenSorted[0].key)}» будет скрыт, сортировка по нему будет снята.
            {promoted ? ` Основной станет сортировка «${sortFieldLabel(promoted.key)}».` : ''}
          </span>
        ) : droppedOverrides.length ? (
          <span className="warn" role="status">У скрываемых графиков будет удалён свой период: {droppedOverrides.map((k) => SIGNALS[k].label).join(', ')}.</span>
        ) : <span className="spacer" />}
      <Button onClick={close}>Отмена</Button>
      <Button type="primary" disabled={noPlots} onClick={apply} data-testid="apply-params">
        Применить · {draft.plots.length} {plural(draft.plots.length, 'график', 'графика', 'графиков')}
      </Button>
    </div>
  );

  const tabs = (
    <div className="cb-editor-tabs" role="tablist" aria-label="Что настроить">
      <button type="button" role="tab" aria-selected={isPlots} onClick={() => p.onTab('plots')} id="tab-plots">
        <span>Графики</span><span>{draft.plots.length} из 18</span>
      </button>
      <button type="button" role="tab" aria-selected={!isPlots} onClick={() => p.onTab('columns')} id="tab-columns">
        <span>Столбцы</span><span>{optionalCount}</span>
      </button>
    </div>
  );

  return (
    <Drawer
      open={p.open}
      onClose={close}
      title="Параметры"
      placement="right"
      width={narrow ? '100%' : Math.min(880, viewport)}
      className="cb-drawer"
      rootClassName="cobalt-drawer-root"
      footer={footer}
      destroyOnClose={false}
      afterOpenChange={(o) => {
        if (!o && opener.current instanceof HTMLElement) opener.current.focus();
      }}
      closeIcon={<CloseOutlined aria-label="Закрыть" />}
    >
      {tabs}
      {narrow && (
        <div style={{ padding: '12px 16px 0' }}>
          <Segmented block value={narrowView} onChange={(v) => setNarrowView(v as 'list' | 'selected')}
            options={[{ value: 'list', label: 'Все параметры' }, { value: 'selected', label: `Выбрано (${selected.length})` }]} />
        </div>
      )}
      <div className={'cb-editor' + (narrow ? ' narrow' : '')} role="tabpanel" aria-labelledby={isPlots ? 'tab-plots' : 'tab-columns'}>
        {(!narrow || narrowView === 'list') && listPane}
        {(!narrow || narrowView === 'selected') && orderPane}
      </div>
    </Drawer>
  );
}
