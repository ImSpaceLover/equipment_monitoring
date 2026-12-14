import { useState } from 'react';
import { App, Button, Card, Col, Descriptions, Row, Segmented, Space, Table, Tag, Typography } from 'antd';
import { PlayCircleOutlined, StopOutlined } from '@ant-design/icons';
import { emulatorApi } from '../api/endpoints';
import { asArray } from '../api/client';
import { usePolling } from '../hooks/usePolling';
import { fmtNum, fmtUtc } from '../utils/format';

interface ScenarioTsnState {
  active?: boolean;
  startedAt?: string | null;
  endsAt?: string | null;
  remainingModelS?: number | null;
  remainingWallS?: number | null;
  pendingOneShot?: boolean;
}
interface Scenario {
  name: string;
  description?: string;
  type?: string;
  durationH?: number | null;
  durationWallS?: number | null;
  active?: boolean;
  tsn?: Record<string, ScenarioTsnState>;
}
interface EmulatorState {
  modelTime?: string;
  timeScale?: number;
  demoMode?: boolean;
  modelStart?: string;
  tsn?: Record<
    string,
    {
      values?: Record<string, unknown>;
      sourceTimestamp?: string;
      lastEvent?: unknown;
      K?: number;
      topOilTrue?: number;
      thetaH?: number;
      activeScenarios?: string[];
    }
  >;
}

const DEFAULT_SCENARIOS = ['overload', 'fan_failure', 'sensor_freeze', 'spike', 'comm_loss', 'short_circuit'];
const NAMES: Record<string, string> = {
  overload: 'Перегрузка K = 1,3 на 3 ч',
  fan_failure: 'Отказ дутья (ONAN при FansOn = true)',
  sensor_freeze: 'Залипание датчика TopOil',
  spike: 'Выброс TopOil +40 °C',
  comm_loss: 'Потеря связи с АСУ ТП',
  short_circuit: 'Сквозное КЗ 10·Iном, 0,3 с',
};

function normalizeScenarios(data: unknown): Scenario[] {
  const arr = asArray<Scenario | string>(data);
  const list = arr.length
    ? arr
    : data && typeof data === 'object' && Array.isArray((data as { scenarios?: unknown }).scenarios)
      ? ((data as { scenarios: (Scenario | string)[] }).scenarios)
      : [];
  const out = list.map((s) => (typeof s === 'string' ? { name: s } : s)).filter((s) => s && s.name);
  return out.length ? out : DEFAULT_SCENARIOS.map((name) => ({ name }));
}

export default function DemoPage() {
  const { message } = App.useApp();
  const [tsn, setTsn] = useState('TSN-1');
  const scenarios = usePolling(async () => normalizeScenarios(await emulatorApi.scenarios().catch(() => null)), 3000);
  const state = usePolling(() => emulatorApi.state() as Promise<EmulatorState>, 2000);
  const [busy, setBusy] = useState<string | null>(null);

  const act = async (name: string, start: boolean) => {
    setBusy(name);
    try {
      if (start) await emulatorApi.start(name, tsn);
      else await emulatorApi.stop(name, tsn);
      message.success(`${start ? 'Запущен' : 'Остановлен'} сценарий ${name} для ${tsn}`);
      void scenarios.reload();
      void state.reload();
    } finally {
      setBusy(null);
    }
  };

  const st = state.data;
  const tsnState = st?.tsn ?? {};

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }}>
      <Card
        title="Сценарии эмулятора АСУ ТП"
        extra={<Segmented options={['TSN-1', 'TSN-2']} value={tsn} onChange={(v) => setTsn(String(v))} />}
      >
        <Table<Scenario>
          size="small"
          rowKey="name"
          pagination={false}
          loading={scenarios.loading && !scenarios.data}
          dataSource={scenarios.data ?? []}
          columns={[
            { title: 'Сценарий', dataIndex: 'name', render: (v) => <span className="mono">{v}</span> },
            { title: 'Описание', render: (_, r) => r.description ?? NAMES[r.name] ?? '' },
            {
              title: 'Длительность',
              render: (_, r) =>
                r.durationH != null
                  ? `${fmtNum(r.durationH, 1)} ч модели`
                  : r.durationWallS != null
                    ? `${fmtNum(r.durationWallS, 0)} с реального времени`
                    : '—',
            },
            {
              title: `Состояние (${tsn})`,
              render: (_, r) => {
                const s = r.tsn?.[tsn];
                if (!s) return r.active ? <Tag color="red">активен</Tag> : <Tag>не активен</Tag>;
                if (!s.active && !s.pendingOneShot) return <Tag>не активен</Tag>;
                return (
                  <span>
                    <Tag color="red">{s.pendingOneShot ? 'ожидает выполнения' : 'активен'}</Tag>
                    {s.remainingWallS != null && <Typography.Text type="secondary">осталось {fmtNum(s.remainingWallS, 0)} с</Typography.Text>}
                  </span>
                );
              },
            },
            {
              title: '',
              render: (_, r) => (
                <Space>
                  <Button
                    size="small"
                    type="primary"
                    icon={<PlayCircleOutlined />}
                    loading={busy === r.name}
                    onClick={() => act(r.name, true)}
                  >
                    Запустить
                  </Button>
                  <Button size="small" icon={<StopOutlined />} disabled={busy === r.name} onClick={() => act(r.name, false)}>
                    Остановить
                  </Button>
                </Space>
              ),
            },
          ]}
        />
      </Card>
      <Card title="Состояние эмулятора" size="small">
        {st ? (
          <>
            <Descriptions size="small" column={4} style={{ marginBottom: 12 }}>
              <Descriptions.Item label="Время модели">{fmtUtc(st.modelTime)}</Descriptions.Item>
              <Descriptions.Item label="Ускорение">×{st.timeScale ?? '—'}</Descriptions.Item>
              <Descriptions.Item label="Демо-режим">{st.demoMode ? 'да' : 'нет'}</Descriptions.Item>
              <Descriptions.Item label="Начало модели">{fmtUtc(st.modelStart)}</Descriptions.Item>
            </Descriptions>
            <Row gutter={16}>
              {Object.entries(tsnState).map(([code, s]) => (
                <Col xs={24} lg={12} key={code}>
                  <Card size="small" title={code}>
                    <Descriptions size="small" column={2}>
                      {Object.entries(s.values ?? {}).map(([k, v]) => (
                        <Descriptions.Item key={k} label={k}>
                          {typeof v === 'boolean' ? (v ? 'вкл' : 'выкл') : fmtNum(v, 2)}
                        </Descriptions.Item>
                      ))}
                      <Descriptions.Item label="K">{fmtNum(s.K, 3)}</Descriptions.Item>
                      <Descriptions.Item label="TopOil (истинная)">{fmtNum(s.topOilTrue, 2)}</Descriptions.Item>
                      <Descriptions.Item label="θh">{fmtNum(s.thetaH, 2)}</Descriptions.Item>
                      <Descriptions.Item label="Метка">{fmtUtc(s.sourceTimestamp)}</Descriptions.Item>
                      <Descriptions.Item label="Сценарии" span={2}>
                        {(s.activeScenarios ?? []).length ? (s.activeScenarios ?? []).map((a) => <Tag color="red" key={a}>{a}</Tag>) : '—'}
                      </Descriptions.Item>
                      {s.lastEvent != null && (
                        <Descriptions.Item label="Последнее событие" span={2}>
                          <span className="mono">{typeof s.lastEvent === 'string' ? s.lastEvent : JSON.stringify(s.lastEvent)}</span>
                        </Descriptions.Item>
                      )}
                    </Descriptions>
                  </Card>
                </Col>
              ))}
            </Row>
          </>
        ) : (
          <Typography.Text type="secondary">Эмулятор недоступен</Typography.Text>
        )}
      </Card>
    </Space>
  );
}
