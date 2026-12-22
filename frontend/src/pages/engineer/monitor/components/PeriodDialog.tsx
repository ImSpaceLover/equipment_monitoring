// «Период», «Свой период», «Перейти к моменту», typed zoom bounds and «Выбрать начало B» (TIME-02/03, CMP-01).
// Exact bounds are typed or picked to the minute in MSK (24 h, four-digit year); validation is inline; nothing is
// applied before «Показать», and «Отмена» leaves the charts untouched.
import { ReactNode, useEffect, useMemo, useState } from 'react';
import { Button, DatePicker, Modal } from 'antd';
import type { Dayjs } from 'dayjs';
import { pickerTime } from '../../../../utils/format';
import { durationLabel, mskDateTime, Range, toIso, toMs } from '../format';
import type { CompareSpec, TimeContext } from '../state';
import {
  availabilityText, Bounds, compareRange, MIN, periodFromPickers, PRESET_DURATIONS, validateCompare, validatePeriod,
} from '../time';
import { useLayer } from './layers';

const FORMAT = 'DD.MM.YYYY HH:mm';

function useFullScreen() {
  const [narrow, setNarrow] = useState(() => typeof window !== 'undefined' && window.innerWidth < 768);
  useEffect(() => {
    const on = () => setNarrow(window.innerWidth < 768);
    window.addEventListener('resize', on);
    return () => window.removeEventListener('resize', on);
  }, []);
  return narrow;
}

function MinutePicker({ id, label, value, onChange, latest, autoFocus }: {
  id: string; label: string; value: Dayjs | null; onChange: (v: Dayjs | null) => void; latest: number | null; autoFocus?: boolean;
}) {
  const max = latest !== null ? pickerTime(latest) : null;
  return (
    <div className="cb-field">
      <label htmlFor={id}>{label}</label>
      <DatePicker id={id} showTime={{ format: 'HH:mm', minuteStep: 1 }} format={FORMAT} value={value} needConfirm={false}
        onChange={(v) => onChange(v ? v.startOf('minute') : null)} allowClear={false} autoFocus={autoFocus}
        placeholder="ДД.ММ.ГГГГ ЧЧ:ММ" style={{ width: '100%' }} getPopupContainer={() => document.body}
        disabledDate={(d) => !!max && d.startOf('day').isAfter(max.startOf('day'))} />
    </div>
  );
}

function Shell({ open, title, onCancel, onOk, okText = 'Показать', okDisabled, children, testId }: {
  open: boolean; title: ReactNode; onCancel: () => void; onOk: () => void; okText?: string; okDisabled?: boolean; children: ReactNode; testId: string;
}) {
  const narrow = useFullScreen();
  useLayer(open);
  return (
    <Modal open={open} title={title} onCancel={onCancel} destroyOnClose width={narrow ? '100vw' : 560}
      className={`cb-dialog${narrow ? ' cb-modal-full' : ''}`} wrapClassName="cobalt-dialog-wrap"
      footer={[
        <Button key="c" onClick={onCancel}>Отмена</Button>,
        <Button key="ok" type="primary" disabled={okDisabled} onClick={onOk} data-testid={`${testId}-ok`}>{okText}</Button>,
      ]}>
      <div data-testid={testId}>{children}</div>
    </Modal>
  );
}

/** Rolling presets or an exact period for one scope. */
export function PeriodDialog({ open, title, initial, current, bounds, note, onApply, onCancel, exactOnly = false, okText }: {
  open: boolean;
  title: string;
  initial: TimeContext;
  /** resolved current window (prefills the exact bounds of a rolling period) */
  current: Range | null;
  bounds: Bounds;
  note?: ReactNode;
  onApply: (t: TimeContext) => void;
  onCancel: () => void;
  exactOnly?: boolean;
  okText?: string;
}) {
  const [mode, setMode] = useState<'live' | 'fixed'>('fixed');
  const [minutes, setMinutes] = useState(1440);
  const [from, setFrom] = useState<Dayjs | null>(null);
  const [to, setTo] = useState<Dayjs | null>(null);
  const [touched, setTouched] = useState(false);

  useEffect(() => {
    if (!open) return;
    const r = initial.mode === 'fixed' ? initial.range : current;
    setMode(exactOnly ? 'fixed' : initial.mode);
    setMinutes(initial.mode === 'live' ? initial.durationMinutes : initial.liveDurationMinutes);
    setFrom(r ? pickerTime(r.from) : null);
    setTo(r ? pickerTime(r.to) : null);
    setTouched(false);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open]);

  const p = periodFromPickers(from, to);
  const error = mode === 'fixed' ? validatePeriod(p.from, p.to, bounds) : null;
  const apply = () => {
    setTouched(true);
    if (mode === 'live') {
      onApply({ mode: 'live', durationMinutes: minutes });
      return;
    }
    if (error) return;
    onApply({ mode: 'fixed', range: { from: toIso(p.from!), to: toIso(p.to!) }, liveDurationMinutes: minutes, reason: 'period' });
  };
  const avail = availabilityText(bounds);

  return (
    <Shell open={open} title={title} onCancel={onCancel} onOk={apply} okText={okText} okDisabled={mode === 'fixed' && !!error && touched} testId="period-dialog">
      {!exactOnly && (
        <div className="cb-seg" role="radiogroup" aria-label="Вид периода">
          <button type="button" role="radio" aria-checked={mode === 'live'} onClick={() => setMode('live')}>Последние</button>
          <button type="button" role="radio" aria-checked={mode === 'fixed'} onClick={() => setMode('fixed')}>Точный период</button>
        </div>
      )}
      {mode === 'live' ? (
        <div className="cb-presets" role="group" aria-label="Длительность">
          {PRESET_DURATIONS.map((m) => (
            <button key={m} type="button" aria-pressed={minutes === m} onClick={() => setMinutes(m)}>{durationLabel(m)}</button>
          ))}
          <p className="hint">Период заканчивается на времени модели и сдвигается вместе с ним.</p>
        </div>
      ) : (
        <>
          <div className="cb-fields">
            <MinutePicker id="period-from" label="Начало, МСК" value={from} onChange={(v) => { setFrom(v); setTouched(true); }} latest={bounds.latest} autoFocus />
            <MinutePicker id="period-to" label="Конец, МСК (не включая)" value={to} onChange={(v) => { setTo(v); setTouched(true); }} latest={bounds.latest} />
          </div>
          <p className={`cb-inline-msg${error && touched ? ' err' : ''}`} role={error && touched ? 'alert' : undefined} data-testid="period-error">
            {error && touched ? error : p.from !== null && p.to !== null ? `Длительность ${durationText(p.to - p.from)}` : '\u00a0'}
          </p>
        </>
      )}
      <ul className="cb-avail" aria-label="Доступные данные">{avail.map((t) => <li key={t}>{t}</li>)}</ul>
      {note && <div className="cb-dialog-note">{note}</div>}
    </Shell>
  );
}

/** «Перейти к моменту»: date and time in MSK; the current duration is centred on it and the cursor pinned. */
export function MomentDialog({ open, initial, bounds, onApply, onCancel }: {
  open: boolean; initial: number | null; bounds: Bounds; onApply: (ms: number) => void; onCancel: () => void;
}) {
  const [at, setAt] = useState<Dayjs | null>(null);
  const [touched, setTouched] = useState(false);
  useEffect(() => {
    if (!open) return;
    setAt(initial !== null ? pickerTime(initial) : null);
    setTouched(false);
  }, [open, initial]);
  const ms = periodFromPickers(at, at).from;
  const error = ms === null ? 'Укажите дату и время' : bounds.latest !== null && ms >= bounds.latest
    ? `Момент должен быть раньше времени модели (${mskDateTime(bounds.latest)})` : null;
  return (
    <Shell open={open} title="Перейти к моменту" okText="Перейти" onCancel={onCancel} okDisabled={!!error && touched}
      onOk={() => { setTouched(true); if (!error && ms !== null) onApply(ms); }} testId="moment-dialog">
      <MinutePicker id="moment-at" label="Момент, МСК" value={at} onChange={(v) => { setAt(v); setTouched(true); }} latest={bounds.latest} autoFocus />
      <p className={`cb-inline-msg${error && touched ? ' err' : ''}`} role={error && touched ? 'alert' : undefined}>
        {error && touched ? error : 'Текущая длительность будет отцентрирована на этом моменте, курсор закреплён.'}
      </p>
      <ul className="cb-avail">{availabilityText(bounds).map((t) => <li key={t}>{t}</li>)}</ul>
    </Shell>
  );
}

/** «Выбрать начало B»: B.to = B.from + D is shown before Apply; identical and future periods are rejected. */
export function CompareStartDialog({ open, A, initial, bounds, onApply, onCancel }: {
  open: boolean; A: Range | null; initial: CompareSpec | null; bounds: Bounds; onApply: (spec: CompareSpec) => void; onCancel: () => void;
}) {
  const [at, setAt] = useState<Dayjs | null>(null);
  const [touched, setTouched] = useState(false);
  useEffect(() => {
    if (!open || !A) return;
    const B = initial ? compareRange(A, initial) : compareRange(A, { preset: 'day' });
    setAt(B ? pickerTime(B.from) : null);
    setTouched(false);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open]);
  const start = periodFromPickers(at, at).from;
  const spec: CompareSpec | null = start !== null ? { preset: 'custom', customFrom: toIso(start) } : null;
  const B = A && spec ? compareRange(A, spec) : null;
  const check = useMemo(() => (A ? validateCompare(A, B, bounds) : { error: 'Нет периода A', warning: null }), [A, B, bounds]);
  const D = A ? toMs(A.to)! - toMs(A.from)! : 0;
  return (
    <Shell open={open} title="Начало периода B" okText="Сравнить" onCancel={onCancel} okDisabled={!!check.error && touched}
      onOk={() => { setTouched(true); if (!check.error && spec) onApply(spec); }} testId="compare-start-dialog">
      <MinutePicker id="compare-from" label="Начало B, МСК" value={at} onChange={(v) => { setAt(v); setTouched(true); }} latest={bounds.latest} autoFocus />
      <dl className="cb-calc">
        <dt>Период A</dt><dd className="mono">{A ? `${mskDateTime(A.from)} – ${mskDateTime(A.to)}` : '—'}</dd>
        <dt>Конец B = начало B + {durationText(D)}</dt><dd className="mono" data-testid="compare-end">{B ? mskDateTime(B.to) : '—'}</dd>
      </dl>
      <p className={`cb-inline-msg${check.error && touched ? ' err' : ''}`} role={check.error && touched ? 'alert' : 'status'} data-testid="compare-check">
        {check.error && touched ? check.error : check.warning ?? '\u00a0'}
      </p>
    </Shell>
  );
}

export function durationText(ms: number): string {
  const m = Math.round(ms / MIN);
  if (m < 60) return `${m} мин`;
  const d = Math.floor(m / 1440);
  const h = Math.floor((m % 1440) / 60);
  const mm = m % 60;
  return [d ? `${d} сут` : '', h ? `${h} ч` : '', mm ? `${mm} мин` : ''].filter(Boolean).join(' ');
}
