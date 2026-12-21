import { useState } from 'react';
import { Alert, App, Button, Card, Checkbox, Grid, Radio, Space, Table, Tag, Tooltip, Typography } from 'antd';
import { ReloadOutlined } from '@ant-design/icons';
import { ApiError } from '../../api/client';
import { Warning } from '../../api/endpoints';
import { isMlWarning, useWarnings } from '../../hooks/useWarnings';
import { fmtNum, fmtMsk, LEVEL_TAG_COLORS } from '../../utils/format';
import { eqLabel, modelVersionLabel, paramName, paramUnit, statusLabel } from '../../utils/labels';

export default function WarningsFeed({
  feed, canAck = true, title = 'Предупреждения',
}: {
  feed: ReturnType<typeof useWarnings>;
  canAck?: boolean;
  title?: string;
}) {
  const { message } = App.useApp();
  const desktop = Grid.useBreakpoint().md;
  const [busy, setBusy] = useState<number[]>([]);
  const [onlyMl, setOnlyMl] = useState(false);
  const ack = async (w: Warning) => {
    setBusy((ids) => [...ids, w.id]);
    try {
      await feed.acknowledge(w);
      message.success(`${eqLabel(w.equipmentId)} · Предупреждение квитировано`);
    } catch (e) {
      message.error(e instanceof ApiError && e.status === 409
        ? 'Состояние изменилось. Проверьте обновлённый уровень предупреждения.'
        : 'Не удалось подтвердить квитирование. Проверьте связь и обновите список.');
    } finally {
      setBusy((ids) => ids.filter((id) => id !== w.id));
    }
  };
  const visible = (w: Warning) => !onlyMl || isMlWarning(w);
  const count = (status: string) => feed.warnings.filter((w) => visible(w) && w.status === status).length;
  const rows = feed.rows.filter(visible).sort((a, b) =>
    (feed.view === 'active' ? (b.level ?? 0) - (a.level ?? 0) : 0)
    || String(b.raisedAt ?? b.ts).localeCompare(String(a.raisedAt ?? a.ts)));
  const empty = feed.view === 'active' ? 'Нет активных предупреждений'
    : feed.view === 'acknowledged' ? 'Нет квитированных предупреждений' : 'Предупреждений нет';

  const action = (r: Warning) => canAck && r.status === 'active' && (
    <Button type="primary" loading={busy.includes(r.id)} onClick={() => void ack(r)}>
      Квитировать
    </Button>
  );
  const status = (r: Warning) => (
    <Space direction="vertical" size={2}>
      <Tag color={statusLabel('warning', r.status).color}>{statusLabel('warning', r.status).text}</Tag>
      {r.ackUser && r.status !== 'active' && (
        <Typography.Text type="secondary">{r.ackUser} · {fmtMsk(r.ackAt)} (реальное время)</Typography.Text>
      )}
    </Space>
  );
  const parameter = (r: Warning) => isMlWarning(r) ? (
    <Tooltip title={`Уровень расхождения измеренной и прогнозной температуры масла от 0 до 4. ${r.mlModelVersion ? modelVersionLabel(r.mlModelVersion) : ''}`}>
      <span tabIndex={0}><Tag color="purple">ML</Tag> Отклонение температуры масла от прогноза</span>
    </Tooltip>
  ) : r.parameterName ?? paramName(r.ruleCode);
  const measure = (r: Warning, v: number | null | undefined) => v == null ? '—'
    : isMlWarning(r) ? `ур. ${fmtNum(v, 0)}` : `${fmtNum(v, 2)} ${paramUnit(r.ruleCode)}`;
  const severity = (r: Warning) => (
    <Tag color={r.status === 'active' ? LEVEL_TAG_COLORS[r.level ?? 0] : 'default'}>Ур. {r.level ?? '—'}</Tag>
  );
  return (
    <Card title={title} className="warning-feed" extra={
      <Space wrap>
        <Checkbox checked={onlyMl} onChange={(e) => setOnlyMl(e.target.checked)}>Только ML</Checkbox>
        <Button aria-label="Обновить предупреждения" icon={<ReloadOutlined />} onClick={feed.reload} />
      </Space>
    }>
      <Radio.Group className="filter-bar" value={feed.view} onChange={(e) => feed.setView(e.target.value)}>
        <Radio.Button value="active">Активные · {feed.available ? count('active') : '—'}</Radio.Button>
        <Radio.Button value="acknowledged">Квитированные · {feed.available ? count('acknowledged') : '—'}</Radio.Button>
        <Radio.Button value="all">Все</Radio.Button>
      </Radio.Group>
      {feed.error && <Alert showIcon type="warning" message="Не удалось обновить предупреждения. Данные могут быть неполными." />}
      {feed.view !== 'active' && <p className="hint">
        Квитирование подтверждает просмотр. При росте уровня предупреждение снова станет активным.
        {feed.view === 'all' && ' Здесь также показаны последние 500 сброшенных событий.'}
      </p>}
      {!rows.length ? (
        <div className="empty-line" role="status">{feed.loading ? 'Загрузка…' : feed.error ? 'Данные недоступны' : empty + (onlyMl ? ' ML' : '')}</div>
      ) : (
        <Table<Warning>
          size="small"
          rowKey="id"
          dataSource={rows}
          pagination={{ pageSize: 8, hideOnSinglePage: true, showSizeChanger: false }}
          columns={[
            {
              title: 'ТСН / уровень', width: 140,
              render: (_, r) => <Space wrap>{eqLabel(r.equipmentId)}{severity(r)}</Space>,
              responsive: ['md'],
            },
            { title: 'Параметр', render: (_, r) => parameter(r), responsive: ['md'] },
            {
              title: 'Значение / уставка', align: 'right', responsive: ['md'],
              render: (_, r) => <>{measure(r, r.value)} / {measure(r, r.setpoint)}</>,
            },
            {
              title: 'Время модели', responsive: ['md'],
              render: (_, r) => <>
                {fmtMsk(r.raisedAt ?? r.ts)}
                <div className="hint">{r.resetAt ? 'Сброс ' + fmtMsk(r.resetAt) : 'Выдержка до ' + fmtMsk(r.holdUntil)}</div>
              </>,
            },
            {
              title: canAck ? 'Статус / действие' : 'Статус', responsive: ['md'],
              render: (_, r) => canAck && r.status === 'active' ? action(r) : status(r),
            },
            {
              title: 'Событие', hidden: !!desktop,
              render: (_, r) => <Space direction="vertical" size={6}>
                <Space>{eqLabel(r.equipmentId)}{severity(r)}{status(r)}</Space>
                {parameter(r)}
                <div>Значение {measure(r, r.value)} · Уставка {measure(r, r.setpoint)}</div>
                <div className="hint">Время модели {fmtMsk(r.raisedAt ?? r.ts)}<br />
                  {r.resetAt ? 'Сброс ' + fmtMsk(r.resetAt) : 'Выдержка до ' + fmtMsk(r.holdUntil)}</div>
                {action(r)}
              </Space>,
            },
          ]}
        />
      )}
    </Card>
  );
}
