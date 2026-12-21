import { useState } from 'react';
import { Alert, App, Badge, Button, Card, Checkbox, Col, Descriptions, Popconfirm, Radio, Row, Space, Table, Tag, Tooltip, Typography } from 'antd';
import { EnvironmentOutlined, ReloadOutlined } from '@ant-design/icons';
import { Channel, collectorApi, CommSession, Equipment, Failure } from '../api/endpoints';
import { useWarnings, warningSummary } from '../hooks/useWarnings';
import { usePolling } from '../hooks/usePolling';
import { useTopic } from '../hooks/useTopic';
import { fmtAge, fmtNum, fmtTs, LEVEL_TAG_COLORS } from '../utils/format';
import { eqInText, eqLabel, EVENT_TYPES, failureKindLabel, paramName, statusLabel, unitLabel } from '../utils/labels';

interface SystemHealth {
  ts?: string;
  source?: string;
  kind?: string;
  channelId?: number | null;
  failureId?: number | null;
  equipmentId?: string | null;
  parameterCode?: string | null;
  description?: string | null;
}

const KIND_NAMES: Record<string, string> = {
  NO_DATA: 'Нет данных',
  RESTORED: 'Восстановлено',
  STORAGE_ERROR: 'Ошибка записи в БД',
  SERVICE_DOWN: 'Сервис недоступен',
  CONNECTION_LOST: 'Потеря связи',
};

function fmtValue(v: unknown) {
  if (typeof v === 'boolean') return v ? 'вкл' : 'выкл';
  if (typeof v === 'string') return eventText(v);
  return fmtNum(v, 2);
}

/** The EVENT channel carries JSON like {"type":"SHORT_CIRCUIT",...}: show the event name, not the JSON. */
function eventText(v: string): string {
  try {
    const o = JSON.parse(v) as Record<string, unknown>;
    const type = String(o.type ?? o.eventType ?? '');
    return EVENT_TYPES[type] ?? (type ? type : 'событие');
  } catch {
    return v.length > 40 ? v.slice(0, 40) + '…' : v;
  }
}

const KEY_PARAMS = ['I_HV', 'U_LV', 'TAP_POS', 'TOP_OIL', 'AMBIENT', 'FANS_ON'];

/** One TSN at a glance: where it is, whether data arrives, open failures, warning level, key live values. */
function TsnSummary({
  eq,
  channels,
  openFailures,
  summary,
  channelError,
}: {
  eq: Equipment;
  channels: Channel[];
  openFailures?: number;
  summary?: ReturnType<typeof warningSummary>;
  channelError: boolean;
}) {
  const signals = channels.filter((c) => c.parameterCode !== 'EVENT');
  const late = signals.filter((c) => c.status && c.status !== 'ok').length;
  const byCode = Object.fromEntries(channels.map((c) => [c.parameterCode, c]));
  const link = channelError
    ? { color: 'orange', text: 'статус каналов неизвестен' }
    : signals.length === 0
      ? { color: 'default', text: 'нет каналов' }
      : late === 0
        ? { color: 'green', text: 'данные поступают' }
        : { color: 'red', text: `Проблемные каналы · ${late} из ${signals.length}` };
  return (
    <Card
      size="small"
      title={
        <Space wrap>
          {eqLabel(eq.code)}
          <Typography.Text type="secondary" style={{ fontWeight: 'normal' }}>
            {eq.name}
          </Typography.Text>
        </Space>
      }
      extra={<Tag color={link.color}>{link.text}</Tag>}
    >
      <Typography.Paragraph type="secondary" style={{ marginBottom: 8 }}>
        <EnvironmentOutlined /> {eq.location ?? 'расположение не указано'}
      </Typography.Paragraph>
      <Space wrap size={[8, 8]} style={{ marginBottom: 8 }}>
        {openFailures == null ? <Tag>Сбои уточняются</Tag> : openFailures > 0 ? <Tag color="red">открытых сбоев ИС: {openFailures}</Tag> : <Tag color="green">сбоев ИС нет</Tag>}
        {!summary ? <Tag>Статус предупреждений неизвестен</Tag> : summary.level > 0 ? (
          <Tag color={LEVEL_TAG_COLORS[Math.min(4, summary.level)]}>Активно · уровень {summary.level}</Tag>
        ) : !summary.acknowledged && <Tag color="green">Нет активных предупреждений</Tag>}
        {!!summary?.acknowledged && <Tag color="blue">Квитировано · {summary.acknowledged}</Tag>}
      </Space>
      <Descriptions size="small" column={{ xs: 1, sm: 2, md: 2, lg: 2, xl: 2, xxl: 3 }}>
        {KEY_PARAMS.map((p) => {
          const c = byCode[p];
          return (
            <Descriptions.Item key={p} label={paramName(p, true)}>
              {c && c.status !== 'ok' ? <Tag color="orange">{statusLabel('channel', c.status).text}</Tag>
                : c ? `${fmtValue(c.lastValue)} ${unitLabel(c.unit)}` : '—'}
            </Descriptions.Item>
          );
        })}
      </Descriptions>
    </Card>
  );
}

export default function OperatorPage() {
  const { notification, message } = App.useApp();
  const [failStatus, setFailStatus] = useState<'open' | 'all'>('open');
  const channels = usePolling(() => collectorApi.channels(), 2000);
  const failures = usePolling(() => collectorApi.failures(failStatus), 5000, [failStatus]);
  const sessions = usePolling(() => collectorApi.sessions(), 5000);
  const equipment = usePolling(() => collectorApi.equipment(), null);
  const feed = useWarnings(10000);
  const [problemsOnly, setProblemsOnly] = useState(false);
  const [live, setLive] = useState<SystemHealth[]>([]);

  useTopic<SystemHealth>('/topic/health', (h) => {
    if (!h || typeof h !== 'object') return;
    setLive((l) => [h, ...l].slice(0, 50));
    const where = [h.equipmentId ? eqLabel(h.equipmentId) : null, h.parameterCode ? paramName(h.parameterCode) : null]
      .filter(Boolean)
      .join(' / ');
    const kind = h.kind ?? '';
    if (kind === 'RESTORED') {
      notification.destroy(`fail-${h.failureId ?? h.channelId ?? kind}`);
      notification.success({
        message: `Связь восстановлена${where ? ': ' + where : ''}`,
        description: h.description ? eqInText(h.description) : undefined,
        placement: 'topRight',
      });
    } else {
      notification.error({
        key: `fail-${h.failureId ?? h.channelId ?? kind}`,
        message: `Сбой ИС: ${KIND_NAMES[kind] ?? failureKindLabel(kind)}${where ? ' — ' + where : ''}`,
        description: `${eqInText(h.description ?? '')} ${h.ts ? '(' + fmtTs(h.ts, true) + ')' : ''}`,
        duration: 0,
        placement: 'topRight',
      });
    }
    void failures.reload();
    void channels.reload();
  });

  const confirm = async (f: Failure) => {
    await collectorApi.confirmFailure(f.id);
    message.success('Устранение подтверждено');
    void failures.reload();
  };

  const chData = channels.data ?? [];
  const delayed = chData.filter((c) => c.status && c.status !== 'ok');
  const lateCount = delayed.length;
  const openCount = (failures.data ?? []).filter((f) => f.status === 'open').length;

  const failed = [
    channels.error && 'каналы', failures.error && 'сбои', sessions.error && 'сеансы',
    equipment.error && 'оборудование', feed.error && 'предупреждения',
  ].filter(Boolean);

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }}>
      {failed.length > 0 && <Alert showIcon type="warning" message={`Данные могут быть устаревшими · ${failed.join(', ')}`}
        action={<Button onClick={() => {
          void channels.reload(); void failures.reload(); void sessions.reload(); void equipment.reload(); feed.reload();
        }}>Повторить</Button>} />}
      <Row gutter={[16, 16]}>
        {(equipment.data ?? []).map((e) => (
          <Col xs={24} lg={12} key={e.code}>
            <TsnSummary
              eq={e}
              channels={chData.filter((c) => c.equipmentCode === e.code)}
              openFailures={failures.error ? undefined : failures.data?.filter((f) => f.status !== 'closed' && f.equipmentCode === e.code).length}
              channelError={!!channels.error}
              summary={feed.available ? warningSummary(feed.warnings, e.code) : undefined}
            />
          </Col>
        ))}
      </Row>
      <Row gutter={[16, 16]}>
        <Col xs={24} xxl={15}>
          <Card
            title={
              <Space>
                Каналы связи с АСУ ТП
                {!channels.error && (lateCount > 0 ? <Tag color="orange">Требуют внимания · {lateCount}</Tag>
                  : chData.length > 0 && <Tag color="green">все в норме</Tag>)}
              </Space>
            }
            extra={<Typography.Text type="secondary">обновление каждые 2 с</Typography.Text>}
          >
            <Checkbox className="filter-bar" checked={problemsOnly} onChange={(e) => setProblemsOnly(e.target.checked)}>
              Только с задержкой или без данных
            </Checkbox>
            <Table<Channel>
              size="small"
              rowKey={(r) => String(r.channelId)}
              loading={channels.loading && !channels.data}
              dataSource={problemsOnly ? delayed : chData}
              locale={{ emptyText: channels.error ? 'Данные недоступны' : problemsOnly && chData.length ? 'Все каналы передают данные вовремя' : 'Нет каналов' }}
              pagination={false}
              scroll={{ x: 760 }}
              rowClassName={(r) => (r.status && r.status !== 'ok' ? 'row-late' : '')}
              columns={[
                { title: 'ТСН', dataIndex: 'equipmentCode', width: 70, render: eqLabel },
                {
                  title: 'Параметр',
                  dataIndex: 'parameterName',
                  render: (v, r) => (
                    <Tooltip title={r.signalAddress ? `Адрес сигнала в АСУ ТП: ${r.signalAddress}` : undefined}>
                      {v ?? paramName(r.parameterCode)}
                    </Tooltip>
                  ),
                },
                {
                  title: 'Статус',
                  dataIndex: 'status',
                  render: (s) =>
                    s === 'ok' ? (
                      <Badge status="success" text="норма" />
                    ) : s ? (
                      <Badge status={s === 'no_data' ? 'error' : 'warning'} text={statusLabel('channel', s).text} />
                    ) : (
                      '—'
                    ),
                },
                { title: 'Последнее значение', dataIndex: 'lastValue', align: 'right', render: (v, r) => `${fmtValue(v ?? r.lastText)} ${unitLabel(r.unit)}` },
                { title: 'Источник (модель)', dataIndex: 'lastSourceTs', render: (v) => fmtTs(v, true) },
                { title: 'Получено (МСК)', dataIndex: 'lastReceivedAt', render: (v) => fmtTs(v, true) },
                { title: 'Возраст', dataIndex: 'ageSeconds', align: 'right', render: (v) => fmtAge(v) },
              ]}
            />
          </Card>
        </Col>
        <Col xs={24} xxl={9}>
          <Card title="Последние события связи (реальное время)" size="small" style={{ marginBottom: 16 }}>
            {live.length === 0 ? (
              <Typography.Text type="secondary">Событий нет</Typography.Text>
            ) : (
              <div style={{ maxHeight: 220, overflow: 'auto' }}>
                {live.map((h, i) => (
                  <div key={i}>
                    <Tag color={h.kind === 'RESTORED' ? 'green' : 'red'}>{KIND_NAMES[h.kind ?? ''] ?? failureKindLabel(h.kind)}</Tag>
                    {fmtTs(h.ts, true)} {h.equipmentId ? eqLabel(h.equipmentId) : ''}{' '}
                    {h.parameterCode ? paramName(h.parameterCode) : ''} {eqInText(h.description ?? '')}
                  </div>
                ))}
              </div>
            )}
          </Card>
          <Card title="Сеансы связи" size="small" extra={<Button size="small" aria-label="Обновить" title="Обновить" icon={<ReloadOutlined />} onClick={() => sessions.reload()} />}>
            <Table<CommSession>
              size="small"
              pagination={{ pageSize: 5, size: 'small' }}
              scroll={{ x: 560 }}
              rowKey={(r) => String(r.id ?? `${r.connectionId}-${r.connectedAt}`)}
              dataSource={sessions.data ?? []}
              columns={[
                { title: 'Подключение', render: (_, r) => r.connectionName ?? r.address ?? r.connectionId ?? '—' },
                { title: 'Начало', dataIndex: 'connectedAt', render: (v) => fmtTs(v, true) },
                { title: 'Конец', dataIndex: 'disconnectedAt', render: (v) => (v ? fmtTs(v, true) : <Tag color="green">активен</Tag>) },
                { title: 'Последний пакет', dataIndex: 'lastPacketAt', render: (v) => fmtTs(v, true) },
                { title: 'Пакетов', dataIndex: 'packetCount', align: 'right', render: (v) => fmtNum(v, 0) },
              ]}
            />
          </Card>
        </Col>
      </Row>
      <Card
        title={
          <Space>
            Сбои информационной системы {openCount > 0 && <Tag color="red">открыто: {openCount}</Tag>}
          </Space>
        }
        extra={
          <Radio.Group size="small" value={failStatus} onChange={(e) => setFailStatus(e.target.value)}>
            <Radio.Button value="open">Открытые</Radio.Button>
            <Radio.Button value="all">Все</Radio.Button>
          </Radio.Group>
        }
      >
        <Table<Failure>
          size="small"
          rowKey="id"
          loading={failures.loading && !failures.data}
          dataSource={failures.data ?? []}
          pagination={{ pageSize: 10 }}
          scroll={{ x: 1100 }}
          locale={{ emptyText: failures.error ? 'Данные недоступны' : 'Сбоев нет' }}
          columns={[
            { title: '№', dataIndex: 'id', width: 60 },
            { title: 'Вид', dataIndex: 'kind', render: (k) => <Tag color="volcano">{KIND_NAMES[k] ?? failureKindLabel(k)}</Tag> },
            {
              title: 'ТСН / параметр',
              render: (_, r) =>
                [r.equipmentCode ? eqLabel(r.equipmentCode) : null, r.parameterCode ? paramName(r.parameterCode) : null]
                  .filter(Boolean)
                  .join(' / ') || '—',
            },
            { title: 'Описание', dataIndex: 'description', render: (v) => eqInText(v ?? '') || '—' },
            { title: 'Обнаружен', dataIndex: 'detectedAt', render: (v) => fmtTs(v, true) },
            { title: 'Восстановлен', dataIndex: 'resolvedAt', render: (v) => fmtTs(v, true) },
            {
              title: 'Статус',
              dataIndex: 'status',
              render: (s) => <Tag color={statusLabel('failure', s).color}>{statusLabel('failure', s).text}</Tag>,
            },
            {
              title: 'Подтвердил',
              dataIndex: 'confirmedBy',
              render: (v) => (v && typeof v === 'object' ? (v as { fullName?: string }).fullName : v) ?? '—',
            },
            {
              title: '',
              render: (_, r) =>
                r.status !== 'closed' && (
                  <Popconfirm title="Подтвердить устранение сбоя?" onConfirm={() => confirm(r)} okText="Да" cancelText="Нет">
                    <Button size="small" type="primary">
                      Подтвердить устранение
                    </Button>
                  </Popconfirm>
                ),
            },
          ]}
        />
      </Card>
    </Space>
  );
}
