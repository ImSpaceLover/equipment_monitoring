import { useState } from 'react';
import { App, Button, Card, Col, Descriptions, Row, Segmented, Space, Table, Tag, Typography } from 'antd';
import { PlayCircleOutlined, StopOutlined } from '@ant-design/icons';
import { emulatorApi } from '../api/endpoints';
import { asArray } from '../api/client';
import { usePolling } from '../hooks/usePolling';
import { fmtNum, fmtUtc } from '../utils/format';
import { diagApi, Warning } from '../api/endpoints';
import WarningsFeed from './engineer/WarningsFeed';
import { eqInText, eqLabel, paramName, paramUnit } from '../utils/labels';

/** Emulator signal names → parameter codes of the seed dictionary. */
const SIGNAL_PARAM: Record<string, string> = {
  I_HV: 'I_HV',
  U_LV: 'U_LV',
  TapPos: 'TAP_POS',
  TopOil: 'TOP_OIL',
  Ambient: 'AMBIENT',
  FansOn: 'FANS_ON',
};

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
const TITLES: Record<string, string> = {
  overload: 'Перегрузка',
  fan_failure: 'Отказ дутья',
  sensor_freeze: 'Залипание датчика',
  spike: 'Выброс показаний',
  comm_loss: 'Потеря связи',
  short_circuit: 'Сквозное КЗ',
};
const scenarioTitle = (n: string) => TITLES[n] ?? n;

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

function eventText(e: unknown): string {
  if (typeof e === 'string') return eqInText(e);
  if (e && typeof e === 'object') {
    const o = e as Record<string, unknown>;
    const type = String(o.eventType ?? o.type ?? '');
    const names: Record<string, string> = { SHORT_CIRCUIT: 'Сквозное короткое замыкание' };
    const parts = [names[type] ?? (type || 'Событие')];
    if (o.multiple != null) parts.push(`${fmtNum(o.multiple, 1)}·Iном`);
    if (o.durationS != null) parts.push(`${fmtNum(o.durationS, 2)} с`);
    return parts.join(', ');
  }
  return '—';
}

export default function DemoPage() {
  const { message } = App.useApp();
  const [tsn, setTsn] = useState('TSN-1');
  const scenarios = usePolling(async () => normalizeScenarios(await emulatorApi.scenarios().catch(() => null)), 3000);
  const state = usePolling(() => emulatorApi.state() as Promise<EmulatorState>, 2000);
  const [busy, setBusy] = useState<string | null>(null);
  const [wStatus, setWStatus] = useState<'open' | 'all'>('open');
  const warnings = usePolling(() => diagApi.warnings(wStatus).catch(() => [] as Warning[]), 5000, [wStatus]);

  const act = async (name: string, start: boolean) => {
    setBusy(name);
    try {
      if (start) await emulatorApi.start(name, tsn);
      else await emulatorApi.stop(name, tsn);
      message.success(`${start ? 'Запущен' : 'Остановлен'} сценарий «${scenarioTitle(name)}» для ${eqLabel(tsn)}`);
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
        extra={
          <Segmented
            options={['TSN-1', 'TSN-2'].map((c) => ({ label: eqLabel(c), value: c }))}
            value={tsn}
            onChange={(v) => setTsn(String(v))}
          />
        }
      >
        <Typography.Paragraph type="secondary">
          Сценарий запускается для выбранного ТСН. Предупреждения, которые он вызывает, появляются в ленте ниже.
        </Typography.Paragraph>
        <Table<Scenario>
          size="small"
          rowKey="name"
          scroll={{ x: 900 }}
          pagination={false}
          loading={scenarios.loading && !scenarios.data}
          dataSource={scenarios.data ?? []}
          columns={[
            { title: 'Сценарий', dataIndex: 'name', render: (v: string) => <strong>{scenarioTitle(v)}</strong> },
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
              title: `Состояние (${eqLabel(tsn)})`,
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
      <WarningsFeed
        title="Предупреждения, вызванные сценариями"
        warnings={warnings.data ?? []}
        loading={warnings.loading && !warnings.data}
        status={wStatus}
        onStatus={setWStatus}
        onChanged={() => void warnings.reload()}
        canAck={false}
      />
      <Card title="Состояние эмулятора" size="small">
        {st ? (
          <>
            <Descriptions size="small" column={{ xs: 1, sm: 2, lg: 4 }} style={{ marginBottom: 12 }}>
              <Descriptions.Item label="Время модели">{fmtUtc(st.modelTime)}</Descriptions.Item>
              <Descriptions.Item label="Ускорение">×{st.timeScale ?? '—'}</Descriptions.Item>
              <Descriptions.Item label="Демонстрационный режим">{st.demoMode ? 'да' : 'нет'}</Descriptions.Item>
              <Descriptions.Item label="Начало модели">{fmtUtc(st.modelStart)}</Descriptions.Item>
            </Descriptions>
            <Row gutter={16}>
              {Object.entries(tsnState).map(([code, s]) => (
                <Col xs={24} lg={12} key={code}>
                  <Card size="small" title={eqLabel(code)}>
                    <Descriptions size="small" column={{ xs: 1, sm: 2 }}>
                      {Object.entries(s.values ?? {}).map(([k, v]) => {
                        const p = SIGNAL_PARAM[k] ?? k;
                        const unit = paramUnit(p);
                        return (
                          <Descriptions.Item key={k} label={paramName(p)}>
                            {typeof v === 'boolean' ? (v ? 'включено' : 'отключено') : `${fmtNum(v, 2)}${unit ? ' ' + unit : ''}`}
                          </Descriptions.Item>
                        );
                      })}
                      <Descriptions.Item label="Коэффициент нагрузки K">{fmtNum(s.K, 3)}</Descriptions.Item>
                      <Descriptions.Item label="Истинная температура верхних слоёв масла">{fmtNum(s.topOilTrue, 2)} °C</Descriptions.Item>
                      <Descriptions.Item label="Температура наиболее нагретой точки θh">{fmtNum(s.thetaH, 2)} °C</Descriptions.Item>
                      <Descriptions.Item label="Метка времени источника">{fmtUtc(s.sourceTimestamp)}</Descriptions.Item>
                      <Descriptions.Item label="Активные сценарии" span={2}>
                        {(s.activeScenarios ?? []).length
                          ? (s.activeScenarios ?? []).map((a) => <Tag color="red" key={a}>{scenarioTitle(a)}</Tag>)
                          : 'нет'}
                      </Descriptions.Item>
                      {s.lastEvent != null && (
                        <Descriptions.Item label="Последнее событие" span={2}>
                          {eventText(s.lastEvent)}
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
