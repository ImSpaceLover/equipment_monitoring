import { useEffect, useMemo, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Col,
  DatePicker,
  Empty,
  Row,
  Segmented,
  Space,
  Statistic,
  Table,
  Tabs,
  Tag,
  Tooltip,
  Typography,
} from 'antd';
import { ReloadOutlined } from '@ant-design/icons';
import type { Dayjs } from 'dayjs';
import {
  AsutpEvent,
  collectorApi,
  DataExtent,
  diagApi,
  Failure,
  MlPoint,
  processingApi,
  Protocol,
  reportsApi,
  testsApi,
  ThermalHistory,
  Warning,
  WorkOrder,
} from '../../api/endpoints';
import { isMlWarning } from '../../hooks/useWarnings';
import { usePolling } from '../../hooks/usePolling';
import TimeChart from '../../components/TimeChart';
import { moscowTime, pickerTime, fromPicker, fmtDate, fmtNum, fmtTs, fmtMsk, LEVEL_TAG_COLORS } from '../../utils/format';
import {
  eqInText,
  eqLabel,
  failureKindLabel,
  paramName,
  statusLabel,
  woKindLabel,
  EVENT_TYPES,
} from '../../utils/labels';
import { MlExplainerPanel } from '../../components/MlExplainer';
import { loadSeries, mlSeries, TEMP_MARKS, temperatureSeries } from './ClassicEngineerPage';

type Range = [Dayjs, Dayjs];
type Preset = 'all' | '30d' | '7d' | '24h' | 'custom';

const PRESETS: { label: string; value: Preset }[] = [
  { label: 'Весь период', value: 'all' },
  { label: '30 сут', value: '30d' },
  { label: '7 сут', value: '7d' },
  { label: '24 ч', value: '24h' },
];

const PRESET_HOURS: Partial<Record<Preset, number>> = { '30d': 720, '7d': 168, '24h': 24 };

function maxOf(h: ThermalHistory | null, key: string): [number, number] | null {
  let best: [number, number] | null = null;
  for (const [t, v] of h?.series[key] ?? []) {
    if (v != null && (!best || v > best[1])) best = [t, v];
  }
  return best;
}

function eventValue(v: unknown): string {
  if (v == null) return '';
  if (typeof v === 'object') {
    const o = v as Record<string, unknown>;
    const parts: string[] = [];
    if (o.multiple != null) parts.push(`${fmtNum(o.multiple, 1)}·Iном`);
    if (o.durationS != null) parts.push(`${fmtNum(o.durationS, 2)} с`);
    if (o.current != null) parts.push(`${fmtNum(o.current, 0)} А`);
    return parts.join(', ');
  }
  return String(v);
}

function Tagged({ t }: { t: { text: string; color?: string } }) {
  return <Tag color={t.color}>{t.text}</Tag>;
}

export default function HistoryPage() {
  const [code, setCode] = useState('TSN-1');
  const [preset, setPreset] = useState<Preset>('all');
  const [custom, setCustom] = useState<Range | null>(null);

  const equipment = usePolling(() => diagApi.equipment(), null);
  const extent = usePolling(() => diagApi.extent(code).catch(() => null as DataExtent | null), null, [code]);
  const ext = extent.data;

  // the period in model time (МСК)
  const range = useMemo<Range | null>(() => {
    if (!ext?.to) return null;
    const end = moscowTime(ext.to);
    const start = ext.from ? moscowTime(ext.from) : end.subtract(24, 'hour');
    if (preset === 'custom' && custom) return custom;
    const h = PRESET_HOURS[preset];
    if (h) {
      const s = end.subtract(h, 'hour');
      return [s.isBefore(start) ? start : s, end];
    }
    return [start, end];
  }, [ext, preset, custom]);

  const fromIso = range?.[0].toISOString();
  const toIso = range?.[1].toISOString();

  const thermal = usePolling(
    () => (fromIso && toIso ? diagApi.thermalHistory(code, { from: fromIso, to: toIso }) : Promise.resolve(null)),
    null,
    [code, fromIso, toIso],
  );
  const ml = usePolling(
    () =>
      fromIso && toIso && ext?.mlTo
        ? diagApi.mlHistoryRange(code, fromIso, toIso).catch(() => [] as MlPoint[])
        : Promise.resolve([] as MlPoint[]),
    null,
    [code, fromIso, toIso, ext?.mlTo],
  );
  const warnings = usePolling(
    () => (fromIso && toIso ? diagApi.warningsFor(code, { from: fromIso, to: toIso }) : Promise.resolve([] as Warning[])),
    null,
    [code, fromIso, toIso],
  );
  const events = usePolling(
    () =>
      fromIso && toIso
        ? processingApi.events(code, { from: fromIso, to: toIso }).catch(() => [] as AsutpEvent[])
        : Promise.resolve([] as AsutpEvent[]),
    null,
    [code, fromIso, toIso],
  );
  // documents and failures carry wall-clock dates: the complete list of the unit is shown
  const protocols = usePolling(() => testsApi.protocolsFor(code).catch(() => [] as Protocol[]), null, [code]);
  const workOrders = usePolling(() => reportsApi.workOrdersFor(code).catch(() => [] as WorkOrder[]), null, [code]);
  const failures = usePolling(() => collectorApi.failuresFor(code).catch(() => [] as Failure[]), null, [code]);

  useEffect(() => {
    setPreset('all');
    setCustom(null);
  }, [code]);

  const reloadAll = () => {
    void extent.reload();
    void protocols.reload();
    void workOrders.reload();
    void failures.reload();
  };

  const h = thermal.data ?? null;
  const tempS = useMemo(() => temperatureSeries(h), [h]);
  const loadS = useMemo(() => loadSeries(h), [h]);
  const mlS = useMemo(() => mlSeries(ml.data ?? []), [ml.data]);
  const maxH = useMemo(() => maxOf(h, 'THETA_H'), [h]);
  const maxOil = useMemo(() => maxOf(h, 'TOP_OIL'), [h]);
  const ws = warnings.data ?? [];
  const byLevel = useMemo(() => {
    const c = [0, 0, 0, 0, 0];
    for (const w of ws) c[Math.max(0, Math.min(4, Number(w.level) || 0))]++;
    return c;
  }, [ws]);
  const eq = (equipment.data ?? []).find((e) => e.code === code);
  const openWo = (workOrders.data ?? []).filter((w) => w.status === 'issued' || w.status === 'in_progress').length;

  const codes = (equipment.data ?? []).map((e) => e.code);
  const options = (codes.length ? codes : ['TSN-1', 'TSN-2']).map((c) => ({ label: eqLabel(c), value: c }));

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }}>
      <Card
        title="История оборудования"
        extra={
          <Tooltip title="Обновить">
            <Button aria-label="Обновить историю" icon={<ReloadOutlined />} onClick={reloadAll} />
          </Tooltip>
        }
      >
        <Space wrap size="middle" style={{ marginBottom: 12 }}>
          <Segmented options={options} value={code} onChange={(v) => setCode(String(v))} />
          <Segmented
            options={PRESETS}
            value={preset === 'custom' ? '' : preset}
            onChange={(v) => {
              setPreset(v as Preset);
              setCustom(null);
            }}
          />
          <DatePicker.RangePicker
            aria-label="Период, время модели МСК"
            showTime={{ format: 'HH:mm' }}
            format="DD.MM.YYYY HH:mm [МСК]"
            value={range ? [pickerTime(range[0]), pickerTime(range[1])] : null}
            onChange={(v) => {
              if (v && v[0] && v[1]) {
                setCustom([fromPicker(v[0]), fromPicker(v[1])]);
                setPreset('custom');
              }
            }}
            disabled={!ext?.to}
          />
        </Space>
        <Typography.Paragraph type="secondary" style={{ marginBottom: 12 }}>
          {eq ? `${eqLabel(eq.code)} — ${eq.name ?? ''}. ` : ''}
          Данные расчёта хранятся с {fmtMsk(ext?.from)} по {fmtMsk(ext?.to)} (время модели, МСК)
          {ext?.mlFrom ? `; прогноз ML — с ${fmtMsk(ext.mlFrom)}` : ''}.
        </Typography.Paragraph>
        {!extent.loading && !ext?.to && (
          <Alert type="info" showIcon message="По этому ТСН ещё нет рассчитанных данных" />
        )}
        <Row gutter={[16, 16]}>
          <Col xs={12} md={6}>
            <Statistic
              title="Макс. температура наиболее нагретой точки θh"
              value={maxH ? fmtNum(maxH[1], 1) : '—'}
              suffix={maxH ? '°C' : undefined}
            />
            {maxH && <Typography.Text type="secondary">{fmtMsk(maxH[0])}</Typography.Text>}
          </Col>
          <Col xs={12} md={6}>
            <Statistic
              title="Макс. температура масла"
              value={maxOil ? fmtNum(maxOil[1], 1) : '—'}
              suffix={maxOil ? '°C' : undefined}
            />
            {maxOil && <Typography.Text type="secondary">{fmtMsk(maxOil[0])}</Typography.Text>}
          </Col>
          <Col xs={12} md={6}>
            <Statistic title="Предупреждений за период" value={ws.length} />
            <Space size={4} wrap>
              {byLevel.map((n, l) =>
                n > 0 ? (
                  <Tag key={l} color={LEVEL_TAG_COLORS[l]}>
                    ур. {l}: {n}
                  </Tag>
                ) : null,
              )}
            </Space>
          </Col>
          <Col xs={12} md={6}>
            <Statistic title="Открытых заданий на работы" value={openWo} />
            <Typography.Text type="secondary">
              протоколов испытаний: {(protocols.data ?? []).length}
            </Typography.Text>
          </Col>
        </Row>
      </Card>

      <Card size="small">
        <Tabs
          items={[
            {
              key: 'temp',
              label: 'Температуры',
              children: tempS.length ? (
                <TimeChart series={tempS} markLines={TEMP_MARKS} loading={thermal.loading} />
              ) : (
                <Empty description={thermal.loading ? 'Загрузка…' : 'Нет данных за период'} />
              ),
            },
            {
              key: 'load',
              label: 'Нагрузка и старение',
              children: loadS.length ? (
                <TimeChart series={loadS} yNames={['А', 'V']} loading={thermal.loading} />
              ) : (
                <Empty description="Нет данных за период" />
              ),
            },
            {
              key: 'ml',
              label: 'Цифровой двойник (ML)',
              children: (
                <>
                  <MlExplainerPanel fit={(ml.data ?? [])[(ml.data ?? []).length - 1]?.fit} />
                  {(ml.data ?? []).length ? (
                    <TimeChart series={mlS} yNames={['°C', 'E, °C; уровень']} loading={ml.loading} />
                  ) : (
                    <Empty description="Нет прогноза ML за период" />
                  )}
                </>
              ),
            },
          ]}
        />
        {h && h.bucketSeconds != null && Number(h.bucketSeconds) > 60 && (
          <Typography.Text type="secondary">
            Длинный период: точка графика — среднее за {fmtNum(Number(h.bucketSeconds) / 60, 0)} мин.
          </Typography.Text>
        )}
      </Card>

      <Card size="small">
        <Tabs
          items={[
            {
              key: 'warnings',
              label: `Предупреждения (${ws.length})`,
              children: (
                <Table<Warning>
                  size="small"
                  rowKey="id"
                  loading={warnings.loading}
                  dataSource={ws}
                  scroll={{ x: 800 }}
                  pagination={{ pageSize: 20, showSizeChanger: false }}
                  columns={[
                    { title: 'Возникло (модель, МСК)', dataIndex: 'raisedAt', render: (v) => fmtMsk(v) },
                    {
                      title: 'Уровень',
                      dataIndex: 'level',
                      render: (l) => <Tag color={LEVEL_TAG_COLORS[Math.max(0, Math.min(4, Number(l) || 0))]}>{l}</Tag>,
                    },
                    {
                      title: 'Параметр',
                      render: (_, r) => r.parameterName ?? paramName(r.ruleCode),
                    },
                    { title: 'Значение', dataIndex: 'value', align: 'right', render: (v, r) => (isMlWarning(r) ? `ур. ${fmtNum(v, 0)}` : fmtNum(v, 2)) },
                    { title: 'Уставка', dataIndex: 'setpoint', align: 'right', render: (v, r) => (isMlWarning(r) ? `ур. ${fmtNum(v, 0)}` : fmtNum(v, 2)) },
                    { title: 'Состояние', dataIndex: 'status', render: (v) => <Tagged t={statusLabel('warning', v)} /> },
                    { title: 'Квитировал', render: (_, r) => r.status !== 'active' && r.ackUser ? r.ackUser : '—' },
                    { title: 'Квитирование (реальное время)', render: (_, r) => r.status !== 'active' ? fmtMsk(r.ackAt) : '—' },
                  ]}
                />
              ),
            },
            {
              key: 'events',
              label: `События АСУ ТП (${(events.data ?? []).length})`,
              children: (
                <Table<AsutpEvent>
                  size="small"
                  rowKey="id"
                  loading={events.loading}
                  dataSource={events.data ?? []}
                  scroll={{ x: 600 }}
                  pagination={{ pageSize: 20, showSizeChanger: false }}
                  columns={[
                    { title: 'Время (модель, МСК)', dataIndex: 'ts', render: (v) => fmtMsk(v) },
                    {
                      title: 'Событие',
                      render: (_, r) => r.eventTypeName ?? EVENT_TYPES[r.eventType ?? ''] ?? r.eventType ?? '—',
                    },
                    { title: 'Параметры', dataIndex: 'value', render: (v) => eventValue(v) || '—' },
                  ]}
                />
              ),
            },
            {
              key: 'protocols',
              label: `Испытания (${(protocols.data ?? []).length})`,
              children: (
                <Table<Protocol>
                  size="small"
                  rowKey="id"
                  loading={protocols.loading}
                  dataSource={protocols.data ?? []}
                  scroll={{ x: 700 }}
                  pagination={{ pageSize: 20, showSizeChanger: false }}
                  columns={[
                    { title: 'Дата испытания', dataIndex: 'testDate', render: (v) => fmtDate(v) },
                    { title: 'Протокол', render: (_, r) => `№ ${r.number ?? r.id}${r.revision ? `, ред. ${r.revision}` : ''}` },
                    { title: 'Вид испытания', render: (_, r) => r.testTypeName ?? r.testTypeCode ?? '—' },
                    { title: 'Состояние', dataIndex: 'status', render: (v) => <Tagged t={statusLabel('protocol', v)} /> },
                    { title: 'Утвердил', render: (_, r) => (r.approvedBy ? `${r.approvedBy}, ${fmtTs(r.approvedAt)}` : '—') },
                  ]}
                />
              ),
            },
            {
              key: 'wo',
              label: `Задания на работы (${(workOrders.data ?? []).length})`,
              children: (
                <Table<WorkOrder>
                  size="small"
                  rowKey="id"
                  loading={workOrders.loading}
                  dataSource={workOrders.data ?? []}
                  scroll={{ x: 800 }}
                  pagination={{ pageSize: 20, showSizeChanger: false }}
                  columns={[
                    { title: 'Выдано', dataIndex: 'createdAt', render: (v) => fmtTs(v) },
                    { title: 'Вид работ', dataIndex: 'kind', render: (v) => woKindLabel(v) },
                    { title: 'Содержание', dataIndex: 'text', render: (v) => eqInText(v) },
                    { title: 'Срок', dataIndex: 'dueDate', render: (v) => fmtDate(v) },
                    { title: 'Состояние', dataIndex: 'status', render: (v) => <Tagged t={statusLabel('workOrder', v)} /> },
                    { title: 'Выдал', dataIndex: 'createdBy', render: (v) => (v as string) ?? '—' },
                  ]}
                />
              ),
            },
            {
              key: 'failures',
              label: `Сбои ИС (${(failures.data ?? []).length})`,
              children: (
                <Table<Failure>
                  size="small"
                  rowKey="id"
                  loading={failures.loading}
                  dataSource={failures.data ?? []}
                  scroll={{ x: 800 }}
                  pagination={{ pageSize: 20, showSizeChanger: false }}
                  columns={[
                    { title: 'Обнаружен', dataIndex: 'detectedAt', render: (v) => fmtTs(v) },
                    { title: 'Вид', dataIndex: 'kind', render: (v) => failureKindLabel(v) },
                    {
                      title: 'Описание',
                      render: (_, r) => eqInText(r.description) || (r.parameterCode ? paramName(r.parameterCode) : '—'),
                    },
                    { title: 'Устранён', dataIndex: 'resolvedAt', render: (v) => (v ? fmtTs(v) : '—') },
                    { title: 'Состояние', dataIndex: 'status', render: (v) => <Tagged t={statusLabel('failure', v)} /> },
                  ]}
                />
              ),
            },
          ]}
        />
        <Typography.Text type="secondary">
          Предупреждения и события АСУ ТП показаны за выбранный период (время модели). Испытания, задания и сбои ИС
          датируются астрономическим временем и показаны полностью.
        </Typography.Text>
      </Card>
    </Space>
  );
}
