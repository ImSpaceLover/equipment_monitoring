import { Button, Input, Popover, Select, Tooltip } from 'antd';
import { InsertRowRightOutlined, LeftOutlined, RightOutlined, SearchOutlined, DownOutlined } from '@ant-design/icons';
import type { FleetCounts, PageSlice } from '../fleet';
import { pageRangeLabel } from '../fleet';
import type { ColumnKey } from '../registry';
import { directionLabel, firstDirection, SortDirection, SortField, SortKey, sortFieldLabel } from '../sorting';
import type { StatusTab } from '../state';
import { useLayer } from './layers';

const countText = (n: number | null) => (n === null ? '—' : String(n));

export function SortEditor({ sort, fields, onChange }: { sort: SortKey[]; fields: SortField[]; onChange: (s: SortKey[]) => void }) {
  const options = fields.map((f) => ({ value: f, label: sortFieldLabel(f) }));
  const setField = (i: number, f: SortField) => {
    const next = [...sort];
    next[i] = { key: f, direction: firstDirection(f) };
    onChange(next.filter((k, j) => next.findIndex((x) => x.key === k.key) === j));
  };
  const setDir = (i: number, d: SortDirection) => onChange(sort.map((k, j) => (j === i ? { ...k, direction: d } : k)));
  const row = (i: number) => {
    const k = sort[i];
    const label = i === 0 ? 'Первое поле' : 'Второе поле';
    return (
      <div className="cb-sort-row" key={i}>
        <span className="prio" aria-hidden="true">{i + 1}</span>
        <Select aria-label={label} value={k?.key} placeholder={i === 0 ? 'Номер оборудования' : 'Не выбрано'} options={options.filter((o) => o.value === k?.key || !sort.some((s) => s.key === o.value))}
          onChange={(f) => setField(i, f)} allowClear={i === 1 || !!k} onClear={() => onChange(sort.filter((_, j) => j !== i))}
          getPopupContainer={(n) => n.parentElement!} />
        <Select aria-label={`Направление: ${label.toLowerCase()}`} value={k?.direction} disabled={!k}
          options={k ? (['desc', 'asc'] as const).map((d) => ({ value: d, label: directionLabel(k.key, d) })) : []}
          onChange={(d) => setDir(i, d)} getPopupContainer={(n) => n.parentElement!} />
      </div>
    );
  };
  return (
    <div className="cb-sort-editor" role="group" aria-label="Порядок сортировки">
      {row(0)}
      {(sort.length >= 1) && row(1)}
      <div className="cb-sort-actions">
        <Button disabled={sort.length < 2} onClick={() => onChange([sort[1], sort[0]])}>Поменять приоритет</Button>
        <Button disabled={!sort.length} onClick={() => onChange([])}>Сбросить сортировку</Button>
      </div>
      <div className="hint">Щелчок по заголовку столбца заменяет сортировку, Shift + щелчок добавляет второе поле. Без сортировки ТСН идут по номеру.</div>
    </div>
  );
}

export interface FleetToolbarProps {
  tab: StatusTab;
  counts: FleetCounts;
  search: string;
  optionalColumns: number;
  sort: SortKey[];
  sortFields: SortField[];
  sortOpen: boolean;
  slice: PageSlice;
  onTab: (t: StatusTab) => void;
  onSearch: (q: string) => void;
  onColumns: () => void;
  onSort: (s: SortKey[]) => void;
  onSortOpen: (open: boolean) => void;
  onPage: (page: number) => void;
}

export default function FleetToolbar(p: FleetToolbarProps) {
  useLayer(p.sortOpen);
  const overlap = p.counts.overlap;
  const tabs: { id: StatusTab; label: string; count: number | null; tip: string }[] = [
    { id: 'all', label: 'Все ТСН', count: p.counts.all, tip: 'Все доступные ТСН' },
    {
      id: 'active', label: 'Активные', count: p.counts.active,
      tip: p.counts.active === null ? 'Состояние предупреждений неизвестно'
        : `ТСН с хотя бы одним активным предупреждением.${overlap ? ` ${overlap} ТСН есть и среди квитированных.` : ''}`,
    },
    {
      id: 'acknowledged', label: 'Квитированные', count: p.counts.acknowledged,
      tip: p.counts.acknowledged === null ? 'Состояние предупреждений неизвестно'
        : `ТСН с квитированным, но не сброшенным предупреждением.${overlap ? ` ${overlap} ТСН есть и среди активных.` : ''}`,
    },
  ];
  return (
    <div className="cb-toolbar">
      <div className="cb-tabs" role="group" aria-label="Фильтр по состоянию">
        {tabs.map((t) => (
          <Tooltip key={t.id} title={t.tip} mouseEnterDelay={0.3}>
            <button type="button" className="cb-tab" aria-pressed={p.tab === t.id} onClick={() => p.onTab(t.id)} data-testid={`tab-${t.id}`}>
              <span>{t.label}</span><span className="count">{countText(t.count)}</span>
            </button>
          </Tooltip>
        ))}
      </div>
      <div className="cb-tools">
        <Input className="cb-search" prefix={<SearchOutlined aria-hidden />} placeholder="Найти ТСН" allowClear value={p.search}
          aria-label="Найти ТСН по номеру, наименованию или месту" onChange={(e) => p.onSearch(e.target.value)} />
        <Button icon={<InsertRowRightOutlined aria-hidden />} onClick={p.onColumns}>Столбцы · {p.optionalColumns}</Button>
        <Popover trigger="click" open={p.sortOpen} onOpenChange={p.onSortOpen} placement="bottomRight" title="Сортировка"
          content={<SortEditor sort={p.sort} fields={p.sortFields} onChange={p.onSort} />}>
          <Button aria-haspopup="dialog" aria-expanded={p.sortOpen}>Сортировка · {p.sort.length} <DownOutlined aria-hidden /></Button>
        </Popover>
        <span className="cb-pagerange" aria-live="off">{pageRangeLabel(p.slice)}</span>
        <Button icon={<LeftOutlined aria-hidden />} aria-label="Предыдущая страница" disabled={p.slice.page <= 0} onClick={() => p.onPage(p.slice.page - 1)} />
        <Button icon={<RightOutlined aria-hidden />} aria-label="Следующая страница" disabled={p.slice.page >= p.slice.pageCount - 1} onClick={() => p.onPage(p.slice.page + 1)} />
      </div>
    </div>
  );
}

export const sortFieldsOf = (columns: ColumnKey[]): SortField[] => ['equipment', ...columns, 'status'];
