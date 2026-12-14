import { useEffect, useState } from 'react';
import { App, Button, Card, Modal, Popconfirm, Space, Table, Tag, Tooltip, Typography } from 'antd';
import { FilePdfOutlined, PlusOutlined, ReloadOutlined } from '@ant-design/icons';
import { Instrument, Protocol, ScheduleItem, TestType, testsApi } from '../../api/endpoints';
import { usePolling } from '../../hooks/usePolling';
import { useTopic } from '../../hooks/useTopic';
import { fmtDate, fmtTs } from '../../utils/format';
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
  const [instruments, setInstruments] = useState<Instrument[]>([]);
  const [pollFast, setPollFast] = useState(false);
  const protocols = usePolling(() => testsApi.protocols(true), pollFast ? 3000 : 30_000, [pollFast]);
  const [formOpen, setFormOpen] = useState(false);
  const [revise, setRevise] = useState<Protocol | null>(null);
  const [preselect, setPreselect] = useState<number | null>(null);
  const [pdf, setPdf] = useState<{ url: string; title: string } | null>(null);

  useEffect(() => {
    testsApi.testTypes().then(setTestTypes).catch(() => {});
    testsApi.instruments().then(setInstruments).catch(() => {});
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
      description: `${n.equipmentId ?? ''}: ${tt?.name ?? n.testTypeCode ?? ''}, срок ${fmtDate(n.dueDate)}`,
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

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }}>
      <Card
        title={
          <Space>
            График периодических проверок
            {overdue > 0 && <Tag color="red">просрочено: {overdue}</Tag>}
            {dueSoon > 0 && <Tag color="orange">срок ≤ 14 дней: {dueSoon}</Tag>}
          </Space>
        }
        extra={
          <Space>
            <Button icon={<ReloadOutlined />} onClick={() => schedule.reload()} />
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
        <Table<ScheduleItem>
          size="small"
          rowKey="id"
          loading={schedule.loading && !schedule.data}
          dataSource={scheduleData}
          pagination={false}
          rowClassName={(r) => {
            const s = scheduleState(r);
            return s === 'overdue' ? 'row-overdue' : s === 'due-soon' ? 'row-due-soon' : '';
          }}
          columns={[
            { title: 'Оборудование', render: (_, r) => <Tooltip title={r.equipmentName}>{r.equipmentCode}</Tooltip> },
            { title: 'Вид испытания', dataIndex: 'testTypeName', render: (v, r) => v ?? r.testTypeCode },
            { title: 'Лаборатория', dataIndex: 'laboratory' },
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
                return s === 'overdue' ? <Tag color="red">просрочено</Tag> : s === 'due-soon' ? <Tag color="orange">скоро</Tag> : <Tag color="green">{r.status === 'planned' || !r.status ? 'в графике' : r.status}</Tag>;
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
        extra={<Button icon={<ReloadOutlined />} onClick={() => protocols.reload()} />}
      >
        <Table<Protocol>
          size="small"
          rowKey="id"
          loading={protocols.loading && !protocols.data}
          dataSource={protocols.data ?? []}
          pagination={{ pageSize: 10 }}
          columns={[
            { title: 'Номер', dataIndex: 'number', render: (v, r) => v ?? r.id },
            { title: 'Ред.', dataIndex: 'revision', align: 'right', width: 60 },
            { title: 'ТСН', dataIndex: 'equipmentCode' },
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
                        {m.message ?? m.reasonCode} {m.parameterCode ? `(${m.parameterCode})` : ''}
                      </Typography.Text>
                    </div>
                  ))}
                  {(r.notes ?? []).map((m, i) => (
                    <div key={'n' + i}>
                      <Typography.Text type="warning">
                        {typeof m === 'string' ? m : `${m.message ?? ''} ${m.parameterCode ? `(${m.parameterCode})` : ''}`}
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
