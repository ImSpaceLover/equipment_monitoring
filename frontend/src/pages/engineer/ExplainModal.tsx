import { useEffect, useState } from 'react';
import { Alert, Button, DatePicker, Descriptions, Empty, Modal, Space, Spin, Table, Tabs, Tag, Typography } from 'antd';
import type { Dayjs } from 'dayjs';
import { diagApi } from '../../api/endpoints';
import { pickerTime, fromPicker, fmtNum, fmtMsk } from '../../utils/format';
import { eqLabel, paramName, paramUnit, reasonLabel, sourceLabel, statusLabel } from '../../utils/labels';
import CalcSteps from './CalcSteps';

type Row = { key: string; name: string; value: unknown; unit?: string; kind?: 'validity' | 'source' | 'reason' | 'bool' };

/** Quantities of the IEC 60076-7 calculation: name, unit and how to show the value. */
const QUANTITIES: Record<string, Omit<Row, 'key' | 'value'>> = {
  K: { name: 'Коэффициент нагрузки K = I / Iном' },
  theta_a: { name: 'Температура наружного воздуха θa', unit: '°C' },
  TOP_OIL_measured: { name: 'Температура верхних слоёв масла (измерение)', unit: '°C' },
  TOP_OIL_validity: { name: 'Достоверность измерения масла', kind: 'validity' },
  TOP_OIL_reason: { name: 'Причина недостоверности', kind: 'reason' },
  thetaOSource: { name: 'Температура масла для расчёта взята из', kind: 'source' },
  theta_o: { name: 'Температура масла θo', unit: '°C' },
  dth1: { name: 'Составляющая превышения Δθh1', unit: 'К' },
  dth2: { name: 'Составляющая превышения Δθh2', unit: 'К' },
  L: { name: 'Накопленный износ изоляции L', unit: 'мин' },
  steady_top_oil_rise: { name: 'Установившееся превышение масла над воздухом', unit: 'К' },
  D_theta_o: { name: 'Приращение температуры масла Dθo за шаг', unit: 'К' },
  D_dth1: { name: 'Приращение Dθh1 за шаг', unit: 'К' },
  D_dth2: { name: 'Приращение Dθh2 за шаг', unit: 'К' },
  Delta_theta_h: { name: 'Превышение наиболее нагретой точки над маслом Δθh', unit: 'К' },
  theta_o_calc: { name: 'Расчётная температура масла θo', unit: '°C' },
  dt_lt_tau_w_half: { name: 'Условие устойчивости Δt < τw / 2 выполнено', kind: 'bool' },
  thetaO: { name: 'Температура масла θo, принятая в расчёт', unit: '°C' },
  thetaOCalc: { name: 'Расчётная температура масла θo', unit: '°C' },
  thetaH: { name: 'Температура наиболее нагретой точки θh', unit: '°C' },
  V: { name: 'Относительная скорость старения V' },
  remainingLifeH: { name: 'Остаточный ресурс изоляции', unit: 'ч' },
  remainingLifePct: { name: 'Остаточный ресурс изоляции', unit: '%' },
};

const SECTIONS: [string, string][] = [
  ['inputs', 'Входные данные'],
  ['constants', 'Паспортные константы'],
  ['previousState', 'Состояние на предыдущем шаге'],
  ['intermediate', 'Промежуточные величины'],
  ['results', 'Результаты'],
];

const NOTES: [RegExp, string][] = [
  [/already stored before a restart/i, 'Минута уже была рассчитана до перезапуска сервиса: износ L повторно не накапливался.'],
  [/calculated top.?oil/i, 'Измерение температуры масла недостоверно: использована расчётная температура масла.'],
];
const translateNote = (n: string) => NOTES.find(([re]) => re.test(n))?.[1] ?? n;

function rowsOf(obj: unknown): Row[] {
  if (!obj || typeof obj !== 'object') return [];
  return Object.entries(obj as Record<string, unknown>).map(([k, v]) => {
    const q = QUANTITIES[k];
    if (q) return { key: k, value: v, ...q };
    // passport constants and measured parameters are codes of table parameter
    return { key: k, value: v, name: paramName(k), unit: paramUnit(k) };
  });
}

function renderValue(r: Row) {
  const v = r.value;
  if (v === null || v === undefined) return '—';
  switch (r.kind) {
    case 'validity': {
      const s = statusLabel('validity', v);
      return <Tag color={s.color}>{s.text}</Tag>;
    }
    case 'source':
      return sourceLabel(v);
    case 'reason':
      return reasonLabel(v);
    case 'bool':
      return v ? 'да' : 'нет';
    default:
      return typeof v === 'number' ? fmtNum(v, Math.abs(v) < 10 ? 4 : 2) : String(v);
  }
}

export default function ExplainModal({ code, ts, onClose }: { code: string | null; ts?: string | null; onClose: () => void }) {
  const [at, setAt] = useState<Dayjs | null>(null);
  const [data, setData] = useState<Record<string, unknown> | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const load = async (t?: string) => {
    if (!code) return;
    setLoading(true);
    setError(null);
    try {
      setData(await diagApi.explain(code, t || undefined));
    } catch (e) {
      setData(null);
      setError((e as Error).message);
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    if (!code) return;
    setAt(ts ? pickerTime(ts) : null);
    void load(ts ?? undefined);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [code, ts]);

  const method = (data?.method ?? {}) as Record<string, unknown>;
  const formulas = (data?.formulas as string[] | undefined) ?? [];
  const notes = (data?.notes as string[] | undefined) ?? [];

  return (
    <Modal
      open={!!code}
      title={`Полный расчёт по МЭК 60076-7 — ${eqLabel(code)}`}
      onCancel={onClose}
      footer={null}
      width={1000}
    >
      <Space wrap style={{ marginBottom: 12 }}>
        <span>Момент расчёта (время модели, МСК):</span>
        <DatePicker
          showTime={{ format: 'HH:mm' }}
          format="DD.MM.YYYY HH:mm [МСК]"
          value={at}
          onChange={(v) => setAt(v ? v.startOf('minute') : null)}
          placeholder="последний расчёт"
          allowClear
        />
        <Button onClick={() => load(at ? fromPicker(at).toISOString() : undefined)}>Показать</Button>
      </Space>
      {error && <Alert type="error" message={error} showIcon />}
      <Spin spinning={loading}>
        {!data && !loading && !error && <Empty description="Расчёт не найден" />}
        {data && (
          <>
            <Descriptions size="small" bordered column={{ xs: 1, md: 2 }} style={{ marginBottom: 12 }}>
              <Descriptions.Item label="ТСН">{eqLabel(data.equipmentId)}</Descriptions.Item>
              <Descriptions.Item label="Момент (время модели)">{fmtMsk(data.ts)}</Descriptions.Item>
              <Descriptions.Item label="Метод">{String(method.name ?? '—')}</Descriptions.Item>
              <Descriptions.Item label="Источник">{sourceLabel(data.source)}</Descriptions.Item>
              <Descriptions.Item label="Нормативный документ" span={2}>
                {String(data.standard ?? '—')}
              </Descriptions.Item>
            </Descriptions>
            {notes.map((n) => (
              <Alert key={n} type="info" showIcon message={translateNote(n)} style={{ marginBottom: 8 }} />
            ))}
            <Tabs
              items={[
                { key: 'steps', label: 'Расчёт по шагам', children: <CalcSteps data={data} /> },
                ...SECTIONS.filter(([k]) => data[k]).map(([k, title]) => ({
                  key: k,
                  label: title,
                  children: (
                    <Table<Row>
                      size="small"
                      pagination={false}
                      rowKey="key"
                      dataSource={rowsOf(data[k])}
                      columns={[
                        { title: 'Величина', dataIndex: 'name' },
                        { title: 'Значение', align: 'right', width: 160, render: (_, r) => renderValue(r) },
                        { title: 'Ед.', dataIndex: 'unit', width: 70 },
                      ]}
                    />
                  ),
                })),
                {
                  key: 'formulas',
                  label: 'Формулы в коде',
                  children: (
                    <ol style={{ paddingLeft: 20 }}>
                      {formulas.map((f) => (
                        <li key={f}>
                          <Typography.Text code>{f}</Typography.Text>
                        </li>
                      ))}
                    </ol>
                  ),
                },
              ]}
            />
          </>
        )}
      </Spin>
    </Modal>
  );
}
