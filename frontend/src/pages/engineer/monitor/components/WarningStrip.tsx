import type { KnownWarnings } from '../hooks';
import { ReactNode, useState } from 'react';
import { Button, Modal } from 'antd';
import { CheckOutlined } from '@ant-design/icons';
import { eqLabel } from '../../../../utils/labels';
import { mskDateTime, mskTime } from '../format';
import type { EquipmentContext, MonitorWarning } from '../types';
import { ACK_MESSAGES, AckMachine, AckTarget, canAcknowledge, evidenceText, orderWarnings } from '../warnings';
import SourceHint from './SourceHint';

function AlertIcon({ quiet }: { quiet?: boolean }) {
  return quiet ? (
    <svg width="34" height="34" viewBox="0 0 24 24" aria-hidden="true" focusable="false"><circle cx="12" cy="12" r="9.5" fill="none" stroke="currentColor" strokeWidth="1.7" /><path d="m7.8 12.2 2.8 2.8 5.6-6" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" /></svg>
  ) : (
    <svg width="36" height="36" viewBox="0 0 24 24" aria-hidden="true" focusable="false"><path d="M12 3 22 20H2z" fill="none" stroke="currentColor" strokeWidth="1.7" strokeLinejoin="round" /><path d="M12 9.5v5" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" /><circle cx="12" cy="17.2" r="1.1" fill="currentColor" /></svg>
  );
}

export interface WarningStripProps {
  equipmentId: string | null;
  context: EquipmentContext | null;
  /** context request failed or warnings are unavailable */
  unknown: boolean;
  loading: boolean;
  /** last warnings received while the service was available; shown as stale when the state is unknown */
  lastKnown?: KnownWarnings | null;
  onRetry?: () => void;
  historical: boolean;
  ack: AckMachine;
  onAck: (w: MonitorWarning, historical: boolean) => void;
  onConfirm: (t: AckTarget) => void;
  onCancel: (id: number) => void;
  onDismiss: (id: number) => void;
  /** extension point (milestone 3): centre the trend window on the warning's model time */
  onOpenEventPeriod: (w: MonitorWarning) => void;
}

/** «Сейчас» — current warnings of the selected TSN (ALM-01..03). */
export default function WarningStrip(p: WarningStripProps) {
  const [expanded, setExpanded] = useState(false);
  const code = p.equipmentId ? eqLabel(p.equipmentId) : '';
  const open = orderWarnings((p.context?.warnings ?? []).filter((w) => w.status !== 'reset'));
  const active = open.filter((w) => w.status === 'active');
  const top = active[0] ?? null;
  const confirmEntry = Object.values(p.ack.entries).find((e) => e.phase === 'confirm');
  const available = !p.unknown && !!p.context?.warningsAvailable;

  if (!p.equipmentId) return null;

  const evidence = (w: MonitorWarning) => evidenceText(w, p.context?.evidence?.[String(w.id)]);

  const ackButton = (w: MonitorWarning, primary: boolean) => {
    const entry = p.ack.entries[w.id];
    const busy = entry?.phase === 'pending' || entry?.phase === 'reconciling';
    if (!p.ack.canAck) return null;
    const enabled = canAcknowledge(w, available, p.ack);
    return (
      <Button type={primary ? 'primary' : 'default'} icon={<CheckOutlined aria-hidden />} loading={busy} disabled={!enabled && !busy}
        onClick={() => p.onAck(w, p.historical)}
        aria-label={primary ? undefined : `Квитировать: ${eqLabel(w.equipmentId)}, уровень ${w.level}`}>
        {entry?.phase === 'timeout' ? 'Повторить' : 'Квитировать'}
      </Button>
    );
  };

  const message = (w: MonitorWarning | null) => {
    if (!w) return null;
    const e = p.ack.entries[w.id];
    if (!e) return null;
    if (e.phase === 'done') return <div className="cb-strip-msg ok" role="status">Квитировано: {e.ackUser ?? '—'} · {mskDateTime(e.ackAt)} (реальное время)</div>;
    const text = ACK_MESSAGES[e.phase];
    if (!text || e.phase === 'pending' || e.phase === 'confirm') return null;
    return (
      <div className="cb-strip-msg" role="alert">
        {text}{' '}
        {e.phase !== 'reconciling' && <button type="button" className="link-btn" onClick={() => p.onDismiss(w.id)}>Скрыть</button>}
      </div>
    );
  };

  let body;
  if (!available) {
    const known = orderWarnings((p.lastKnown?.warnings ?? []).filter((w) => w.status !== 'reset'));
    const staleEvidence = (w: MonitorWarning) => evidenceText(w, p.lastKnown?.evidence?.[String(w.id)]);
    body = (
      <div className="cb-strip unknown" data-testid="warning-strip" role="region" aria-label={`Сейчас: ${code}, состояние предупреждений неизвестно`}>
        <span className="cb-strip-icon"><AlertIcon /></span>
        <div>
          <p className="cb-strip-title">{code} · Состояние предупреждений неизвестно</p>
          <div className="cb-strip-sub">
            <span>{p.loading && !known.length ? 'Загрузка предупреждений…' : 'Квитирование недоступно до получения актуальных данных'}</span>
            {p.onRetry && !p.loading && <button type="button" className="link-btn" onClick={p.onRetry}>Повторить</button>}
          </div>
          {known.length > 0 && (
            <div className="cb-strip-links">
              <span className="stale" data-testid="stale-warnings">
                Последние известные: {known.filter((w) => w.status === 'active').length} активных
                {p.lastKnown?.asOf ? ` на ${mskDateTime(p.lastKnown.asOf)}` : ''} · устарело
              </span>
              <button type="button" className="link-btn" onClick={() => setExpanded((x) => !x)} aria-expanded={expanded}>
                {expanded ? 'Скрыть' : `Показать (${known.length})`}
              </button>
            </div>
          )}
        </div>
        <div className="cb-strip-actions" />
        {expanded && known.length > 0 && (
          <WarningList items={known} evidence={staleEvidence} ackButton={() => null} message={() => null} onOpen={p.onOpenEventPeriod} stale />
        )}
      </div>
    );
  } else if (!top) {
    const ackd = open.filter((w) => w.status === 'acknowledged');
    body = (
      <div className="cb-strip quiet" data-testid="warning-strip" role="region" aria-label={`Сейчас: ${code}`}>
        <span className="cb-strip-icon"><AlertIcon quiet /></span>
        <div>
          <p className="cb-strip-title">{code} · Нет активных предупреждений</p>
          <div className="cb-strip-sub">
            <span>Сейчас · {mskTime(p.context?.modelTo)} МСК</span>
            {ackd.length > 0 && <button type="button" className="link-btn" onClick={() => setExpanded((x) => !x)} aria-expanded={expanded}>
              Квитированные ({ackd.length})</button>}
          </div>
        </div>
        <div className="cb-strip-actions" />
        {expanded && ackd.length > 0 && <WarningList items={ackd} evidence={evidence} ackButton={ackButton} message={message} onOpen={p.onOpenEventPeriod} />}
      </div>
    );
  } else {
    const ev = evidence(top);
    const evHint = [
      'Рассчитано ML-моделью',
      [p.context?.evidence?.[String(top.id)]?.modelVersion ? `версия ${p.context?.evidence?.[String(top.id)]?.modelVersion}` : null,
        ev.interval ? `час модели ${ev.interval}` : null].filter(Boolean).join(' · ') || null,
    ];
    body = (
      <div className="cb-strip" data-testid="warning-strip" role="region" aria-label={`Сейчас: ${code}, активных предупреждений ${active.length}`}>
        <span className="cb-strip-icon"><AlertIcon /></span>
        <div>
          <p className="cb-strip-title">
            <span>{code} · {ev.title}</span>
            {ev.title.includes('ML') && <SourceHint name="Отклонение E" lines={evHint} label="Источник: отклонение E" />}
          </p>
          <div className="cb-strip-sub">
            <span>Сейчас · {ev.interval ?? `возникло ${mskDateTime(top.raisedAt)}`}</span>
            <span className={`cb-level l${top.level}`}>Уровень {top.level}</span>
            {ev.threshold && <span>{ev.threshold}{ev.coverage ? ` · ${ev.coverage}` : ''}</span>}
          </div>
          <div className="cb-strip-links">
            <button type="button" className="link-btn" onClick={() => setExpanded((x) => !x)} aria-expanded={expanded} data-testid="all-warnings">
              Все предупреждения ({open.length})
            </button>
            <button type="button" className="link-btn" onClick={() => p.onOpenEventPeriod(top)}>Открыть период события</button>
          </div>
        </div>
        <div className="cb-strip-actions">
          {ackButton(top, true)}
          {message(top)}
        </div>
        {expanded && <WarningList items={open} evidence={evidence} ackButton={ackButton} message={message} onOpen={p.onOpenEventPeriod} />}
      </div>
    );
  }

  return (
    <>
      {body}
      <Modal open={!!confirmEntry} title="Квитировать текущее предупреждение?" okText="Квитировать" cancelText="Отмена"
        onOk={() => confirmEntry && p.onConfirm(confirmEntry.target)} onCancel={() => confirmEntry && p.onCancel(confirmEntry.target.id)}
        destroyOnClose>
        {confirmEntry && (
          <p>
            Квитировать текущее предупреждение {eqLabel(confirmEntry.target.equipmentId)}, уровень {confirmEntry.target.level}?
            {' '}Возникло {mskDateTime(confirmEntry.target.raisedAt)}. Графики показывают прошлый период; квитирование относится к текущему состоянию.
          </p>
        )}
      </Modal>
    </>
  );
}

function WarningList({ items, evidence, ackButton, message, onOpen, stale = false }: {
  items: MonitorWarning[];
  evidence: (w: MonitorWarning) => ReturnType<typeof evidenceText>;
  ackButton: (w: MonitorWarning, primary: boolean) => ReactNode;
  message: (w: MonitorWarning) => ReactNode;
  onOpen: (w: MonitorWarning) => void;
  stale?: boolean;
}) {
  return (
    <ul className="cb-strip-list" aria-label={stale ? 'Последние известные предупреждения (устарело)' : 'Открытые предупреждения'}>
      {items.map((w) => {
        const ev = evidence(w);
        return (
          <li key={w.id} data-testid={`warning-${w.id}`}>
            <div>
              <div><span className={`cb-level l${w.level}`}>Уровень {w.level}</span> · {ev.title}</div>
              <div className="meta">
                {stale && <span className="stale">Устарело · </span>}
                {w.status === 'acknowledged'
                  ? `Квитировано: ${w.ackUser ?? '—'} · ${mskDateTime(w.ackAt)} (реальное время)`
                  : stale ? 'было активно' : 'Активно'}
                {' · '}возникло {mskDateTime(w.raisedAt)}{ev.threshold ? ` · ${ev.threshold}` : ''}{ev.coverage ? ` · ${ev.coverage}` : ''}
              </div>
              <button type="button" className="link-btn" onClick={() => onOpen(w)}>Открыть период события</button>
            </div>
            <div className="cb-strip-actions">
              {w.status === 'active' && ackButton(w, false)}
              {message(w)}
            </div>
          </li>
        );
      })}
    </ul>
  );
}
