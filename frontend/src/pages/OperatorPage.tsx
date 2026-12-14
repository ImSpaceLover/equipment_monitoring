import { useState } from 'react';
import { App, Badge, Button, Card, Col, Popconfirm, Radio, Row, Space, Table, Tag, Tooltip, Typography } from 'antd';
import { ReloadOutlined } from '@ant-design/icons';
import { Channel, collectorApi, CommSession, Failure } from '../api/endpoints';
import { usePolling } from '../hooks/usePolling';
import { useTopic } from '../hooks/useTopic';
import { fmtAge, fmtNum, fmtTs } from '../utils/format';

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

const STATUS_TAG: Record<string, { color: string; text: string }> = {
  open: { color: 'red', text: 'открыт' },
  resolved: { color: 'orange', text: 'восстановлено, ждёт подтверждения' },
  closed: { color: 'green', text: 'закрыт' },
};

function fmtValue(v: unknown) {
  if (typeof v === 'boolean') return v ? 'вкл' : 'выкл';
  if (typeof v === 'string' && v.length > 40) return v.slice(0, 40) + '…';
  return fmtNum(v, 2);
}

export default function OperatorPage() {
  const { notification, message } = App.useApp();
  const [failStatus, setFailStatus] = useState<'open' | 'all'>('open');
  const channels = usePolling(() => collectorApi.channels(), 2000);
  const failures = usePolling(() => collectorApi.failures(failStatus), 5000, [failStatus]);
  const sessions = usePolling(() => collectorApi.sessions(), 5000);
  const [live, setLive] = useState<SystemHealth[]>([]);

  useTopic<SystemHealth>('/topic/health', (h) => {
    if (!h || typeof h !== 'object') return;
    setLive((l) => [h, ...l].slice(0, 50));
    const where = [h.equipmentId, h.parameterCode].filter(Boolean).join(' / ');
    const kind = h.kind ?? '';
    if (kind === 'RESTORED') {
      notification.success({
        message: `Связь восстановлена${where ? ': ' + where : ''}`,
        description: h.description ?? undefined,
        placement: 'topRight',
      });
    } else {
      notification.error({
        key: `fail-${h.failureId ?? h.channelId ?? kind}`,
        message: `Сбой ИС: ${KIND_NAMES[kind] ?? kind}${where ? ' — ' + where : ''}`,
        description: `${h.description ?? ''} ${h.ts ? '(' + fmtTs(h.ts, true) + ')' : ''}`,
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
  const lateCount = chData.filter((c) => c.status && c.status !== 'ok').length;
  const openCount = (failures.data ?? []).filter((f) => f.status === 'open').length;

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }}>
      <Row gutter={16}>
        <Col xs={24} xl={15}>
          <Card
            title={
              <Space>
                Каналы связи с АСУ ТП
                {lateCount > 0 ? <Tag color="orange">с задержкой: {lateCount}</Tag> : chData.length > 0 && <Tag color="green">все в норме</Tag>}
              </Space>
            }
            extra={<Typography.Text type="secondary">обновление каждые 2 с</Typography.Text>}
          >
            <Table<Channel>
              size="small"
              rowKey={(r) => String(r.channelId)}
              loading={channels.loading && !channels.data}
              dataSource={chData}
              pagination={false}
              rowClassName={(r) => (r.status && r.status !== 'ok' ? 'row-late' : '')}
              columns={[
                { title: 'ТСН', dataIndex: 'equipmentCode', width: 70 },
                {
                  title: 'Параметр',
                  dataIndex: 'parameterName',
                  render: (v, r) => (
                    <Tooltip title={r.signalAddress}>
                      {v ?? r.parameterCode} <Typography.Text type="secondary" className="mono">{r.parameterCode}</Typography.Text>
                    </Tooltip>
                  ),
                },
                { title: 'Значение', dataIndex: 'lastValue', align: 'right', render: (v, r) => `${fmtValue(v)} ${r.unit ?? ''}` },
                { title: 'Метка источника', dataIndex: 'lastSourceTs', render: (v) => fmtTs(v, true) },
                { title: 'Получено', dataIndex: 'lastReceivedAt', render: (v) => fmtTs(v, true) },
                { title: 'Возраст', dataIndex: 'ageSeconds', align: 'right', render: (v) => fmtAge(v) },
                {
                  title: 'Статус',
                  dataIndex: 'status',
                  render: (s) =>
                    s === 'ok' ? <Badge status="success" text="норма" /> : s ? <Badge status="warning" text="задержка" /> : '—',
                },
              ]}
            />
          </Card>
        </Col>
        <Col xs={24} xl={9}>
          <Card title="Последние события связи (реальное время)" size="small" style={{ marginBottom: 16 }}>
            {live.length === 0 ? (
              <Typography.Text type="secondary">Событий нет</Typography.Text>
            ) : (
              <div style={{ maxHeight: 220, overflow: 'auto' }}>
                {live.map((h, i) => (
                  <div key={i}>
                    <Tag color={h.kind === 'RESTORED' ? 'green' : 'red'}>{KIND_NAMES[h.kind ?? ''] ?? h.kind}</Tag>
                    {fmtTs(h.ts, true)} {h.equipmentId ?? ''} {h.parameterCode ?? ''} {h.description ?? ''}
                  </div>
                ))}
              </div>
            )}
          </Card>
          <Card title="Сеансы связи" size="small" extra={<Button size="small" icon={<ReloadOutlined />} onClick={() => sessions.reload()} />}>
            <Table<CommSession>
              size="small"
              pagination={{ pageSize: 5, size: 'small' }}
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
          locale={{ emptyText: 'Сбоев нет' }}
          columns={[
            { title: '№', dataIndex: 'id', width: 60 },
            { title: 'Вид', dataIndex: 'kind', render: (k) => <Tag color="volcano">{KIND_NAMES[k] ?? k}</Tag> },
            { title: 'ТСН / параметр', render: (_, r) => [r.equipmentCode, r.parameterCode].filter(Boolean).join(' / ') || '—' },
            { title: 'Канал', dataIndex: 'channelId', render: (v) => v ?? '—' },
            { title: 'Описание', dataIndex: 'description' },
            { title: 'Обнаружен', dataIndex: 'detectedAt', render: (v) => fmtTs(v, true) },
            { title: 'Восстановлен', dataIndex: 'resolvedAt', render: (v) => fmtTs(v, true) },
            {
              title: 'Статус',
              dataIndex: 'status',
              render: (s) => <Tag color={STATUS_TAG[s]?.color}>{STATUS_TAG[s]?.text ?? s}</Tag>,
            },
            { title: 'Подтвердил', dataIndex: 'confirmedBy', render: (v) => v ?? '—' },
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
