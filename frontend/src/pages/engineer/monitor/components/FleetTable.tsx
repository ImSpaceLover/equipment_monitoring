import { KeyboardEvent, MouseEvent, ReactNode, useRef } from 'react';
import { Tooltip } from 'antd';
import { eqLabel } from '../../../../utils/labels';
import { describeCell, statusOf, StatusView } from '../quality';
import { ColumnKey, columnHeader, SIGNALS } from '../registry';
import { headerHint, STATUS_HINT, valueHint } from '../hints';
import { SortField, SortKey, directionLabel, sortFieldLabel } from '../sorting';
import type { SnapshotRow } from '../types';
import SourceHint from './SourceHint';

export function StatusIcon({ kind }: { kind: StatusView['kind'] }) {
  const common = { width: 20, height: 20, viewBox: '0 0 20 20', 'aria-hidden': true, focusable: false } as const;
  if (kind === 'level') {
    return <svg {...common}><path d="M10 2.6 18 16.8H2z" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinejoin="round" /><path d="M10 8v4.2" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" /><circle cx="10" cy="14.4" r="1" fill="currentColor" /></svg>;
  }
  if (kind === 'acknowledged') {
    return <svg {...common}><path d="m1.8 10.6 3.4 3.4 6.6-7.2M8.6 13.6l.6.5 7.8-8.3" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round" /></svg>;
  }
  if (kind === 'normal') {
    return <svg {...common}><circle cx="10" cy="10" r="8" fill="none" stroke="currentColor" strokeWidth="1.6" /><path d="m6.4 10.2 2.4 2.4 4.8-5" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round" /></svg>;
  }
  return <svg {...common}><circle cx="10" cy="10" r="8" fill="none" stroke="currentColor" strokeWidth="1.6" strokeDasharray="3 2.4" /><path d="M8 7.6a2.2 2.2 0 1 1 2.8 2.1c-.6.2-.8.6-.8 1.2v.5" fill="none" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" /><circle cx="10" cy="14.2" r=".9" fill="currentColor" /></svg>;
}

export function StatusBadge({ st }: { st: StatusView }) {
  return (
    <span className={`cb-status ${st.tone}`}>
      <StatusIcon kind={st.kind} />
      <span>{st.text}</span>
      {st.extra && <span className="extra">{st.extra}</span>}
    </span>
  );
}

function ValueCell({ k, row, modelTo }: { k: ColumnKey; row: SnapshotRow; modelTo: string | null }) {
  const v = row.values[k];
  const c = describeCell(k, v, modelTo);
  const body = (
    <span className={`cb-cell ${c.state}`} data-state={c.state}>
      <span className="val">{c.text}</span>
      {c.unit && c.text !== '—' && <span className="unit">{c.unit}</span>}
      {c.badge && <span className="badge">· {c.badge}</span>}
      {c.state !== 'current' && c.reason && <span className="sr-only">. {c.reason}</span>}
    </span>
  );
  return (
    <span className="cb-cellwrap">
      <Tooltip title={<div>{c.details.map((d, i) => <div key={i}>{d}</div>)}</div>} mouseEnterDelay={0.4}>{body}</Tooltip>
      {c.state === 'fallback' && <SourceHint name={SIGNALS[k].label} lines={valueHint(k, v)} />}
    </span>
  );
}

export interface FleetTableProps {
  rows: SnapshotRow[];
  columns: ColumnKey[];
  sort: SortKey[];
  selected: string | null;
  modelTo: string | null;
  warningsAvailable: boolean;
  /** no current server response: statuses must not read «В норме» */
  disconnected?: boolean;
  /** skeleton rows on first load: as many as the page will hold */
  skeletonRows?: number;
  eventHour?: { from: string; to: string } | null;
  loading: boolean;
  empty?: ReactNode;
  onSort: (field: SortField, additive: boolean) => void;
  onSelect: (code: string) => void;
  /** focus inside or pointer over the rows: live reordering waits */
  onHoldChange: (kind: 'focus' | 'hover', on: boolean) => void;
}

export default function FleetTable(p: FleetTableProps) {
  const body = useRef<HTMLTableSectionElement>(null);
  const primary = p.sort[0]?.key;
  const header = (field: SortField, label: string, hint?: string[], className = '') => {
    const idx = p.sort.findIndex((k) => k.key === field);
    const key = idx >= 0 ? p.sort[idx] : null;
    const arrow = key ? (key.direction === 'desc' ? '↓' : '↑') : '';
    const desc = key ? `, сортировка ${idx + 1}: ${directionLabel(field, key.direction)}` : '';
    return (
      <th scope="col" key={field} className={className + (key ? ' sorted' : '')}
        aria-sort={primary === field && key ? (key.direction === 'asc' ? 'ascending' : 'descending') : undefined}>
        <span className="th-inner">
          <button type="button" className="th-sort" data-sort={field}
            aria-label={`${label}${desc}. Сортировать; с Shift — добавить второе поле`}
            onClick={(e: MouseEvent) => p.onSort(field, e.shiftKey)}
            onKeyDown={(e: KeyboardEvent) => {
              if ((e.key === 'Enter' || e.key === ' ') && e.shiftKey) {
                e.preventDefault();
                p.onSort(field, true);
              }
            }}>
            <span>{label}</span>
            {arrow && <span className="arrow" aria-hidden="true">{arrow}</span>}
            {key && p.sort.length > 1 && <span className="prio" aria-hidden="true">{idx + 1}</span>}
          </button>
          {hint && <SourceHint name={label} lines={hint} />}
        </span>
      </th>
    );
  };

  const select = (code: string) => (e: MouseEvent) => {
    e.stopPropagation();
    p.onSelect(code);
  };

  return (
    <div className="cb-table-wrap" role="region" aria-label="Парк ТСН" tabIndex={-1} id="fleet-table">
      <table className="cb-table" data-testid="fleet-table">
        <caption className="sr-only">Парк ТСН. {p.sort.length ? p.sort.map((k) => `${sortFieldLabel(k.key)} ${directionLabel(k.key, k.direction)}`).join(', затем ') : 'По номеру оборудования'}</caption>
        <thead>
          <tr>
            {header('equipment', 'Оборудование', undefined, 'eq-col')}
            {p.columns.map((k) => header(k, columnHeader(k), headerHint(k, { eventHour: p.eventHour, modelTo: p.modelTo })))}
            {header('status', 'Состояние', STATUS_HINT, 'status-col')}
            <th className="chev" aria-hidden="true" />
          </tr>
        </thead>
        <tbody
          ref={body}
          onMouseEnter={() => p.onHoldChange('hover', true)}
          onMouseLeave={() => p.onHoldChange('hover', false)}
          onFocus={() => p.onHoldChange('focus', true)}
          onBlur={(e) => { if (!body.current?.contains(e.relatedTarget as Node)) p.onHoldChange('focus', false); }}
        >
          {p.loading && !p.rows.length && Array.from({ length: p.skeletonRows ?? 6 }, (_, i) => (
            <tr key={`sk${i}`} aria-hidden="true">
              <th className="eq-cell"><span className="cb-skeleton" /></th>
              {p.columns.map((k) => <td key={k}><span className="cb-skeleton" /></td>)}
              <td className="status-cell"><span className="cb-skeleton" /></td>
              <td className="chev" />
            </tr>
          ))}
          {!p.loading && !p.rows.length && (
            <tr><td colSpan={p.columns.length + 3} className="cb-empty">{p.empty}</td></tr>
          )}
          {p.rows.map((r) => {
            const st = statusOf(r, p.warningsAvailable, p.modelTo, p.disconnected);
            const sel = r.equipmentId === p.selected;
            return (
              <tr key={r.equipmentId} className={sel ? 'sel' : undefined} onClick={() => p.onSelect(r.equipmentId)}
                data-code={r.equipmentId} data-testid={`fleet-row-${r.equipmentId}`}>
                <th scope="row" className="eq-cell">
                  <button type="button" className="eq-btn" aria-pressed={sel} onClick={select(r.equipmentId)}
                    aria-label={`${eqLabel(r.equipmentId)}${r.name ? ', ' + r.name : ''}${sel ? ', выбран' : ''}`}>
                    {eqLabel(r.equipmentId)}
                  </button>
                  <span className="eq-status"><StatusBadge st={st} /></span>
                </th>
                {p.columns.map((k) => <td key={k}><ValueCell k={k} row={r} modelTo={p.modelTo} /></td>)}
                <td className="status-cell">
                  <Tooltip title={st.explain} mouseEnterDelay={0.4}><span><StatusBadge st={st} /></span></Tooltip>
                </td>
                <td className="chev" aria-hidden="true">›</td>
              </tr>
            );
          })}
        </tbody>
      </table>
    </div>
  );
}
