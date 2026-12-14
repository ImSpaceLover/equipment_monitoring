import { App, Button, Card, Radio, Space, Table, Tag, Typography } from 'antd';
import { diagApi, Warning } from '../../api/endpoints';
import { fmtNum, fmtUtc, LEVEL_TAG_COLORS, PARAM_NAMES } from '../../utils/format';

const STATUS: Record<string, { color: string; text: string }> = {
  active: { color: 'red', text: 'активно' },
  acknowledged: { color: 'blue', text: 'квитировано' },
  reset: { color: 'default', text: 'сброшено' },
};

export default function WarningsFeed({
  warnings,
  status,
  onStatus,
  onChanged,
  loading,
}: {
  warnings: Warning[];
  status: 'open' | 'all';
  onStatus: (s: 'open' | 'all') => void;
  onChanged: (w: Warning | undefined, id: number) => void;
  loading?: boolean;
}) {
  const { message } = App.useApp();
  const ack = async (w: Warning) => {
    const res = await diagApi.ack(w.id);
    message.success('Предупреждение квитировано');
    onChanged(res && typeof res === 'object' ? res : undefined, w.id);
  };
  const sorted = [...warnings].sort((a, b) => String(b.raisedAt ?? b.ts).localeCompare(String(a.raisedAt ?? a.ts)));
  return (
    <Card
      title={
        <Space>
          Лента предупреждений
          <Tag color="red">{warnings.filter((w) => w.status === 'active').length} активных</Tag>
        </Space>
      }
      extra={
        <Radio.Group size="small" value={status} onChange={(e) => onStatus(e.target.value)}>
          <Radio.Button value="open">Открытые</Radio.Button>
          <Radio.Button value="all">Все</Radio.Button>
        </Radio.Group>
      }
    >
      <Table<Warning>
        size="small"
        rowKey="id"
        loading={loading}
        dataSource={sorted}
        pagination={{ pageSize: 8 }}
        locale={{ emptyText: 'Предупреждений нет' }}
        columns={[
          {
            title: 'Ур.',
            dataIndex: 'level',
            width: 50,
            render: (l) => <Tag color={LEVEL_TAG_COLORS[Math.min(4, Math.max(0, Number(l) || 0))]}>{l ?? '—'}</Tag>,
          },
          { title: 'ТСН', dataIndex: 'equipmentId', render: (v, r) => <span title={r.equipmentName}>{v}</span> },
          {
            title: 'Параметр',
            render: (_, r) => (
              <span>
                {r.parameterName ?? PARAM_NAMES[r.ruleCode ?? ''] ?? r.ruleCode}{' '}
                {r.source === 'ml' && <Tag color="purple">ML {r.mlModelVersion ?? ''}</Tag>}
              </span>
            ),
          },
          { title: 'Значение', dataIndex: 'value', align: 'right', render: (v) => fmtNum(v, 2) },
          { title: 'Уставка', dataIndex: 'setpoint', align: 'right', render: (v) => fmtNum(v, 2) },
          { title: 'Возникло', dataIndex: 'raisedAt', render: (v, r) => fmtUtc(v ?? r.ts) },
          { title: 'Выдержка до', dataIndex: 'holdUntil', render: fmtUtc },
          {
            title: 'Статус',
            dataIndex: 'status',
            render: (s, r) => (
              <span>
                <Tag color={STATUS[s]?.color}>{STATUS[s]?.text ?? s}</Tag>
                {r.ackUser && (
                  <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                    {r.ackUser}
                  </Typography.Text>
                )}
              </span>
            ),
          },
          {
            title: '',
            render: (_, r) =>
              r.status === 'active' && (
                <Button size="small" type="primary" onClick={() => ack(r)}>
                  Квитировать
                </Button>
              ),
          },
        ]}
      />
    </Card>
  );
}
