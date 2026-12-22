import { Modal } from 'antd';
import { eqLabel, monitorQualityLabel, monitorSourceLabel } from '../../../../utils/labels';
import { formatWithUnit, intervalLabel, Range } from '../format';
import { SIGNALS, SignalKey } from '../registry';
import { restingValue } from '../series';
import type { SeriesDto } from '../types';
import Sparkline from './Sparkline';

/**
 * Placeholder of the expanded chart (milestone 3 replaces it: axes, zoom, cursor pin, A/B comparison,
 * local period, values table). Keeps the TSN identity and the current alarm count visible.
 */
export default function PlotModal({ k, equipmentId, activeCount, series, range, onClose }: {
  k: SignalKey | null;
  equipmentId: string;
  activeCount: number | null;
  series: SeriesDto | undefined;
  range: Range | null;
  onClose: () => void;
}) {
  const d = k ? SIGNALS[k] : null;
  const rows = (series?.points ?? []).slice(-12).reverse();
  return (
    <Modal open={!!k} onCancel={onClose} footer={null} width={960} destroyOnClose
      title={d ? `${eqLabel(equipmentId)} · ${d.label}${activeCount ? ` · активных предупреждений: ${activeCount}` : ''}` : ''}>
      {k && d && range && (
        <div className="cobalt" style={{ background: 'transparent' }}>
          <p className="hint" style={{ marginTop: 0 }}>
            {intervalLabel(range.from, range.to)} · {monitorSourceLabel(series?.source ?? d.source)} · последнее значение {restingValue(k, series).text}
          </p>
          <Sparkline k={k} series={series} range={range} height={260} axes />
          <table className="cb-table" style={{ minWidth: 0, marginTop: 16 }}>
            <caption className="sr-only">Последние интервалы</caption>
            <thead><tr><th scope="col">Интервал</th><th scope="col">Значение</th><th scope="col">Качество</th></tr></thead>
            <tbody>
              {rows.map((pt) => (
                <tr key={pt.ts} style={{ height: 36, cursor: 'default' }}>
                  <td className="mono" style={{ fontSize: 14 }}>{intervalLabel(pt.ts, pt.to)}</td>
                  <td style={{ fontSize: 15 }}>{pt.value === null ? '—' : formatWithUnit(k, k === 'FANS_ON' ? pt.value === 1 : pt.value)}</td>
                  <td style={{ fontSize: 14 }}>{monitorQualityLabel(pt.quality)}{pt.expected ? ` · ${pt.valid ?? 0} из ${pt.expected}` : ''}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </Modal>
  );
}
