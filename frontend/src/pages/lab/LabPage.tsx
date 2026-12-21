import { useEffect, useState } from 'react';
import { Alert, App, Button, Card, Col, Descriptions, Modal, Popconfirm, Radio, Row, Space, Table, Tag, Tooltip, Typography } from 'antd';
import { EnvironmentOutlined, FilePdfOutlined, PlusOutlined, ReloadOutlined } from '@ant-design/icons';
import { Equipment, Instrument, Protocol, ScheduleItem, TestType, testsApi } from '../../api/endpoints';
import { usePolling } from '../../hooks/usePolling';
import { useTopic } from '../../hooks/useTopic';
import { dayjs, fmtDate, fmtTs } from '../../utils/format';
import { eqInText, eqLabel, labLabel, paramName, statusLabel } from '../../utils/labels';
import ProtocolForm from './ProtocolForm';

interface NotificationMessage {
  ts?: string;
  equipmentId?: string;
  testTypeCode?: string;
  dueDate?: string;
  kind?: string;
}

const PROTOCOL_STATUS: Record<string, { color: string; text: string }> = {
  draft: { color: 'blue', text: 'черновик' },
  needs_fix: { color: 'red', text: 'требует исправления' },
  approved: { color: 'green', text: 'утверждён' },
  superseded: { color: 'default', text: 'заменён' },
};

function scheduleState(r: ScheduleItem): 'overdue' | 'due-soon' | 'ok' {
  const d = r.daysLeft ?? (r.nextDate ? Math.ceil((Date.parse(r.nextDate) - Date.now()) / 86400000) : null);
  if (r.status === 'overdue' || (d != null && d < 0)) return 'overdue';
  if (d != null && d <= 14) return 'due-soon';
  return 'ok';
}

export default function LabPage() {
  const { message, notification } = App.useApp();
  const schedule = usePolling(() => testsApi.schedule(), 60_000);
  const [testTypes, setTestTypes] = useState<TestType[]>([]);
  const [equipment, setEquipment] = useState<Equipment[]>([]);
  const [instruments, setInstruments] = useState<Instrument[]>([]);
  const [dueFilter, setDueFilter] = useState<'all' | 'overdue' | 'due-soon'>('all');
  const [protocolFilter, setProtocolFilter] = useState<'all' | 'needs_fix' | 'draft'>('all');
  const [pollFast, setPollFast] = useState(false);
  const protocols = usePolling(() => testsApi.protocols(true), pollFast ? 3000 : 30_000, [pollFast]);
  const [formOpen, setFormOpen] = useState(false);
  const [revise, setRevise] = useState<Protocol | null>(null);
  const [preselect, setPreselect] = useState<number | null>(null);
  const [pdf, setPdf] = useState<{ url: string; title: string } | null>(null);

  useEffect(() => {
    testsApi.testTypes().then(setTestTypes).catch(() => {});
    testsApi.instruments().then(setInstruments).catch(() => {});
    testsApi.equipment().then(setEquipment).catch(() => {});
  }, []);

  // poll every 3 s while some protocol waits for validation
  useEffect(() => {
    setPollFast((protocols.data ?? []).some((p) => p.status === 'draft' && !p.validated));
  }, [protocols.data]);

  useTopic<NotificationMessage>('/topic/notifications', (n) => {
    if (!n) return;
    const overdue = n.kind === 'OVERDUE';
    const tt = testTypes.find((t) => t.code === n.testTypeCode);
    notification[overdue ? 'error' : 'warning']({
      key: `notif-${n.equipmentId}-${n.testTypeCode}`,
      message: overdue ? 'Срок испытания прошёл' : 'Приближается срок испытания',
      description: `${eqLabel(n.equipmentId)}: ${tt?.name ?? n.testTypeCode ?? ''}, срок ${fmtDate(n.dueDate)}`,
      placement: 'topRight',
      duration: 10,
    });
    void schedule.reload();
  });

  const approve = async (p: Protocol) => {
    await testsApi.approve(p.id);
    message.success('Протокол утверждён');
    void protocols.reload();
    void schedule.reload();
  };

  const openPdf = async (p: Protocol) => {
    const blob = await testsApi.pdf(p.id);
    const url = URL.createObjectURL(blob.type ? blob : new Blob([blob], { type: 'application/pdf' }));
    setPdf({ url, title: `Протокол ${p.number ?? p.id}` });
  };

  const closePdf = () => {
    if (pdf) URL.revokeObjectURL(pdf.url);
    setPdf(null);
  };

  const scheduleData = schedule.data ?? [];
  const overdue = scheduleData.filter((r) => scheduleState(r) === 'overdue').length;
  const dueSoon = scheduleData.filter((r) => scheduleState(r) === 'due-soon').length;

  const location = (code?: string) => equipment.find((e) => e.code === code)?.location;
  const protocolList = protocols.data ?? [];

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }}>
      <Row gutter={[16, 16]}>
        {equipment.map((e) => {
          const rows = scheduleData.filter((r) => r.equipmentCode === e.code);
          const next = [...rows].sort((a, b) => String(a.nextDate).localeCompare(String(b.nextDate)))[0];
          const lastApproved = protocolList
            .filter((p) => p.equipmentCode === e.code && p.status === 'approved')
            .sort((a, b) => String(b.testDate).localeCompare(String(a.testDate)))[0];
          const st = statusLabel('equipment', e.status);
          const over = rows.filter((r) => scheduleState(r) === 'overdue').length;
          return (
            <Col xs={24} lg={12} key={e.code}>
              <Card
                size="small"
                title={
                  <Space wrap>
                    <span>{eqLabel(e.code)}</span>
                    <Typography.Text type="secondary" style={{ fontWeight: 'normal' }}>
                      {e.name}
                    </Typography.Text>
                  </Space>
                }
                extra={<Tag color={st.color}>{st.text}</Tag>}
              >
                <Typography.Paragraph style={{ fontSize: 16, marginBottom: 12 }}>
                  <EnvironmentOutlined style={{ color: '#1f5fa8', marginRight: 6 }} />
                  {e.location ?? 'расположение не указано'}
                </Typography.Paragraph>
                <Descriptions size="small" column={1}>
                  <Descriptions.Item label="Ближайшее испытание">
                    {next ? (
                      <span>
                        {next.testTypeName}, {fmtDate(next.nextDate)}{' '}
                        {scheduleState(next) === 'overdue' && <Tag color="red">просрочено</Tag>}
                      </span>
                    ) : (
                      '—'
                    )}
                  </Descriptions.Item>
                  <Descriptions.Item label="Просрочено испытаний">{schedule.error || !schedule.data ? '—' : over || 'нет'}</Descriptions.Item>
                  <Descriptions.Item label="Последний утверждённый протокол">
                    {lastApproved ? `${lastApproved.number ?? ''} от ${fmtDate(lastApproved.testDate)}` : '—'}
                  </Descriptions.Item>
                </Descriptions>
              </Card>
            </Col>
          );
        })}
      </Row>

      <Card
        title={
          <Space wrap>
            График периодических проверок
          </Space>
        }
        extra={
          <Space>
            <Button aria-label="Обновить" title="Обновить" icon={<ReloadOutlined />} onClick={() => schedule.reload()} />
            <Button
              type="primary"
              icon={<PlusOutlined />}
              onClick={() => {
                setRevise(null);
                setPreselect(null);
                setFormOpen(true);
              }}
            >
              Ввести результаты
            </Button>
          </Space>
        }
      >
        {schedule.error != null && <Alert type="warning" showIcon message="Не удалось обновить график. Данные могут быть устаревшими." />}
        <Radio.Group className="filter-bar" value={dueFilter} onChange={(e) => setDueFilter(e.target.value)}>
          <Radio.Button value="all">Все испытания</Radio.Button>
          <Radio.Button value="overdue">Просрочены · {schedule.data ? overdue : '—'}</Radio.Button>
          <Radio.Button value="due-soon">В течение 14 дней · {schedule.data ? dueSoon : '—'}</Radio.Button>
        </Radio.Group>
        <Table<ScheduleItem>
          size="small"
          rowKey="id"
          loading={schedule.loading && !schedule.data}
          dataSource={dueFilter === 'all' ? scheduleData : scheduleData.filter((r) => scheduleState(r) === dueFilter)}
          locale={{ emptyText: schedule.error ? 'График недоступен' : 'Нет испытаний с таким сроком' }}
          pagination={false}
          scroll={{ x: 1100 }}
          rowClassName={(r) => {
            const s = scheduleState(r);
            return s === 'overdue' ? 'row-overdue' : s === 'due-soon' ? 'row-due-soon' : '';
          }}
          columns={[
            { title: 'ТСН', render: (_, r) => <Tooltip title={r.equipmentName}>{eqLabel(r.equipmentCode)}</Tooltip> },
            {
              title: 'Расположение',
              render: (_, r) => (
                <Typography.Text type="secondary">{location(r.equipmentCode) ?? '—'}</Typography.Text>
              ),
            },
            { title: 'Вид испытания', dataIndex: 'testTypeName', render: (v, r) => v ?? r.testTypeCode },
            { title: 'Лаборатория', dataIndex: 'laboratory', render: labLabel },
            { title: 'Период, мес', dataIndex: 'periodMonths', align: 'right' },
            { title: 'Последнее', dataIndex: 'lastDate', render: fmtDate },
            {
              title: 'Следующее',
              dataIndex: 'nextDate',
              render: fmtDate,
              sorter: (a, b) => String(a.nextDate).localeCompare(String(b.nextDate)),
              defaultSortOrder: 'ascend',
            },
            {
              title: 'Осталось, дн',
              dataIndex: 'daysLeft',
              align: 'right',
              render: (v, r) => {
                const s = scheduleState(r);
                return <Typography.Text type={s === 'overdue' ? 'danger' : s === 'due-soon' ? 'warning' : undefined}>{v ?? '—'}</Typography.Text>;
              },
            },
            {
              title: 'Статус',
              render: (_, r) => {
                const s = scheduleState(r);
                return s === 'overdue' ? <Tag color="red">просрочено</Tag> : s === 'due-soon' ? <Tag color="orange">скоро</Tag> : <Tag color={statusLabel('schedule', r.status ?? 'planned').color}>{statusLabel('schedule', r.status ?? 'planned').text}</Tag>;
              },
            },
            {
              title: '',
              render: (_, r) => (
                <Button
                  size="small"
                  onClick={() => {
                    setRevise(null);
                    setPreselect(r.id);
                    setFormOpen(true);
                  }}
                >
                  Ввести результаты
                </Button>
              ),
            },
          ]}
        />
      </Card>

      <Card
        title={
          <Space>
            Протоколы испытаний
            {pollFast && <Tag color="processing">ожидается проверка условий…</Tag>}
          </Space>
        }
        extra={<Button aria-label="Обновить" title="Обновить" icon={<ReloadOutlined />} onClick={() => protocols.reload()} />}
      >
        {protocols.error != null && <Alert type="warning" showIcon message="Не удалось обновить протоколы. Данные могут быть устаревшими." />}
        <Radio.Group className="filter-bar" value={protocolFilter} onChange={(e) => setProtocolFilter(e.target.value)}>
          <Radio.Button value="all">Все протоколы</Radio.Button>
          <Radio.Button value="needs_fix">Требуют исправления · {protocols.data?.filter((p) => p.status === 'needs_fix').length ?? '—'}</Radio.Button>
          <Radio.Button value="draft">Черновики · {protocols.data?.filter((p) => p.status === 'draft').length ?? '—'}</Radio.Button>
        </Radio.Group>
        <Table<Protocol>
          size="small"
          rowKey="id"
          loading={protocols.loading && !protocols.data}
          dataSource={protocolFilter === 'all' ? protocolList : protocolList.filter((p) => p.status === protocolFilter)}
          locale={{ emptyText: protocols.error ? 'Протоколы недоступны' : 'Нет протоколов с таким статусом' }}
          pagination={{ pageSize: 10 }}
          scroll={{ x: 1200 }}
          columns={[
            { title: 'Номер', dataIndex: 'number', render: (v, r) => v ?? r.id },
            { title: 'Ред.', dataIndex: 'revision', align: 'right', width: 60 },
            { title: 'ТСН', dataIndex: 'equipmentCode', render: eqLabel },
            { title: 'Вид испытания', dataIndex: 'testTypeName' },
            { title: 'Дата', dataIndex: 'testDate', render: fmtDate },
            {
              title: 'Статус',
              dataIndex: 'status',
              render: (s, r) => (
                <Space size={4} wrap>
                  <Tag color={PROTOCOL_STATUS[s]?.color}>{PROTOCOL_STATUS[s]?.text ?? s}</Tag>
                  {s === 'draft' && r.validated === false && <Tag color="processing">на проверке</Tag>}
                  {s === 'draft' && r.validated && <Tag color="cyan">проверен</Tag>}
                </Space>
              ),
            },
            {
              title: 'Замечания',
              render: (_, r) => (
                <div>
                  {(r.remarks ?? []).map((m, i) => (
                    <div key={i}>
                      <Typography.Text type="danger">
                        {m.message ? eqInText(m.message) : paramName(m.parameterCode)}
                      </Typography.Text>
                    </div>
                  ))}
                  {(r.notes ?? []).map((m, i) => (
                    <div key={'n' + i}>
                      <Typography.Text type="warning">
                        {typeof m === 'string' ? eqInText(m) : m.message ? eqInText(m.message) : paramName(m.parameterCode)}
                      </Typography.Text>
                    </div>
                  ))}
                  {!(r.remarks ?? []).length && !(r.notes ?? []).length && '—'}
                </div>
              ),
            },
            { title: 'Автор', dataIndex: 'createdBy' },
            {
              title: 'Утверждён',
              render: (_, r) => (r.approvedAt ? `${r.approvedBy ?? ''} ${fmtTs(r.approvedAt)}` : '—'),
            },
            {
              title: '',
              render: (_, r) => (
                <Space size={4} wrap>
                  {r.status === 'draft' && (
                    <Popconfirm title="Утвердить протокол?" onConfirm={() => approve(r)} okText="Да" cancelText="Нет">
                      <Button size="small" type="primary" disabled={r.validated === false}>
                        Утвердить
                      </Button>
                    </Popconfirm>
                  )}
                  {(r.status === 'needs_fix' || r.status === 'draft') && (
                    <Button
                      size="small"
                      danger={r.status === 'needs_fix'}
                      onClick={() => {
                        setRevise(r);
                        setFormOpen(true);
                      }}
                    >
                      Исправить
                    </Button>
                  )}
                  <Button size="small" icon={<FilePdfOutlined />} onClick={() => openPdf(r)}>
                    PDF
                  </Button>
                </Space>
              ),
            },
          ]}
        />
      </Card>

      <Card title="Средства измерений" size="small">
        <Table<Instrument>
          size="small"
          rowKey="id"
          dataSource={instruments}
          pagination={false}
          scroll={{ x: 600 }}
          columns={[
            { title: 'Наименование', dataIndex: 'name' },
            { title: 'Заводской номер', dataIndex: 'serialNo' },
            { title: 'Поверка действует до', dataIndex: 'verifiedUntil', render: fmtDate },
            {
              title: 'Состояние поверки',
              render: (_, r) => {
                const days = r.verifiedUntil ? dayjs(r.verifiedUntil).diff(dayjs(), 'day') : null;
                if (r.expired || (days != null && days < 0)) return <Tag color="red">просрочена — применять нельзя</Tag>;
                if (days != null && days <= 60) return <Tag color="orange">истекает через {days} дн.</Tag>;
                return <Tag color="green">действует</Tag>;
              },
            },
          ]}
        />
      </Card>

      <ProtocolForm
        open={formOpen}
        onClose={() => setFormOpen(false)}
        onSaved={() => {
          setFormOpen(false);
          message.success('Протокол сохранён и отправлен на проверку условий');
          setPollFast(true);
          void protocols.reload();
        }}
        schedule={scheduleData}
        testTypes={testTypes}
        instruments={instruments}
        revise={revise}
        preselect={preselect}
      />

      <Modal
        open={!!pdf}
        title={pdf?.title}
        onCancel={closePdf}
        width="80%"
        footer={[
          <Button key="tab" onClick={() => pdf && window.open(pdf.url, '_blank')}>
            Открыть в новой вкладке
          </Button>,
          <Button key="close" type="primary" onClick={closePdf}>
            Закрыть
          </Button>,
        ]}
      >
        {pdf && <iframe title="pdf" src={pdf.url} style={{ width: '100%', height: '75vh', border: 0 }} />}
      </Modal>
    </Space>
  );
}
