import { App, Button, Card, Radio, Space, Table, Tag, Tooltip, Typography } from 'antd';
import { diagApi, Warning } from '../../api/endpoints';
import { fmtNum, fmtUtc, LEVEL_TAG_COLORS } from '../../utils/format';
import { eqLabel, modelVersionLabel, paramName, statusLabel } from '../../utils/labels';


export default function WarningsFeed({
  warnings,
  status,
  onStatus,
  onChanged,
  loading,
  canAck = true,
  title = 'Лента предупреждений',
}: {
  warnings: Warning[];
  status: 'open' | 'all';
  onStatus: (s: 'open' | 'all') => void;
  onChanged: (w: Warning | undefined, id: number) => void;
  loading?: boolean;
  canAck?: boolean;
  title?: string;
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
          {title}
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
        scroll={{ x: 900 }}
        locale={{ emptyText: 'Предупреждений нет' }}
        columns={[
          {
            title: 'Ур.',
            dataIndex: 'level',
            width: 50,
            render: (l) => <Tag color={LEVEL_TAG_COLORS[Math.min(4, Math.max(0, Number(l) || 0))]}>{l ?? '—'}</Tag>,
          },
          { title: 'ТСН', dataIndex: 'equipmentId', render: (v, r) => <span title={r.equipmentName}>{eqLabel(v)}</span> },
          {
            title: 'Параметр',
            render: (_, r) => (
              <span>
                {r.parameterName ?? paramName(r.ruleCode)}{' '}
                {r.source === 'ml' && (
                  <Tooltip
                    title={
                      <>
                        Измеренная температура верхних слоёв масла отличается от прогноза ML-модели. «Значение» и
                        «Уставка» здесь — уровень расхождения 0–4 (сколько часов из последних 6 |E| превышало FIT), а не
                        температура.
                        {r.mlModelVersion ? ` Модель ${modelVersionLabel(r.mlModelVersion)}.` : ''}
                      </>
                    }
                  >
                    <Tag color="purple" tabIndex={0}>ML-модель</Tag>
                  </Tooltip>
                )}
              </span>
            ),
          },
          { title: 'Значение', dataIndex: 'value', align: 'right', render: (v, r) => (r.source === 'ml' ? `ур. ${fmtNum(v, 0)}` : fmtNum(v, 2)) },
          { title: 'Уставка', dataIndex: 'setpoint', align: 'right', render: (v, r) => (r.source === 'ml' ? `ур. ${fmtNum(v, 0)}` : fmtNum(v, 2)) },
          { title: 'Возникло', dataIndex: 'raisedAt', render: (v, r) => fmtUtc(v ?? r.ts) },
          { title: 'Выдержка до', dataIndex: 'holdUntil', render: fmtUtc },
          {
            title: 'Статус',
            dataIndex: 'status',
            render: (s, r) => (
              <span>
                <Tag color={statusLabel('warning', s).color}>{statusLabel('warning', s).text}</Tag>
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
              canAck && r.status === 'active' && (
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
