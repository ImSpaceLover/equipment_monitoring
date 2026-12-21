import { useEffect, useState } from 'react';
import {
  App,
  Button,
  Card,
  Checkbox,
  DatePicker,
  Drawer,
  Form,
  Input,
  Modal,
  Popconfirm,
  Select,
  Space,
  Spin,
  Table,
  Tag,
} from 'antd';
import { FileWordOutlined, FilePdfOutlined, PlusOutlined, ReloadOutlined } from '@ant-design/icons';
import { collectorApi, diagApi, Report, reportsApi, ScheduleItem, testsApi, WorkOrder } from '../../api/endpoints';
import { usePolling } from '../../hooks/usePolling';
import ReportPreview from '../../components/ReportPreview';
import { dayjs, fmtDate, fmtTs } from '../../utils/format';
import { eqLabel } from '../../utils/labels';

const REPORT_STATUS: Record<string, { color: string; text: string }> = {
  draft: { color: 'blue', text: 'проект' },
  approved: { color: 'green', text: 'утверждён' },
};
const WO_STATUS: Record<string, { color: string; text: string }> = {
  issued: { color: 'blue', text: 'выдано' },
  open: { color: 'blue', text: 'открыто' },
  in_progress: { color: 'gold', text: 'в работе' },
  done: { color: 'green', text: 'выполнено' },
  cancelled: { color: 'default', text: 'отменено' },
};
const WO_KIND: Record<string, string> = { maintenance: 'Техническое обслуживание', extra_test: 'Внеочередные испытания' };

export default function ReportsPage() {
  const { message } = App.useApp();
  const reports = usePolling(() => reportsApi.list(), 30_000);
  const workOrders = usePolling(() => reportsApi.workOrders(), 30_000);
  const [codes, setCodes] = useState<string[]>([]);
  const [schedule, setSchedule] = useState<ScheduleItem[]>([]);
  const [createOpen, setCreateOpen] = useState(false);
  const [creating, setCreating] = useState(false);
  const [view, setView] = useState<{ id: number; data: Record<string, unknown> | null } | null>(null);
  const [woFor, setWoFor] = useState<Report | null>(null);
  const [form] = Form.useForm();
  const [woForm] = Form.useForm();
  const woKind = Form.useWatch('kind', woForm);
  const woEquipment = Form.useWatch('equipmentCode', woForm);

  useEffect(() => {
    diagApi
      .equipment()
      .then((l) => setCodes(l.map((e) => e.code)))
      .catch(() => {});
    collectorApi
      .equipment()
      .then((l) => l.length && setCodes((c) => (c.length ? c : l.map((e) => e.code))))
      .catch(() => {});
    testsApi.schedule().then(setSchedule).catch(() => {});
  }, []);

  const create = async () => {
    const v = await form.validateFields();
    setCreating(true);
    try {
      const body = {
        periodFrom: v.period?.[0]?.toISOString(),
        periodTo: v.period?.[1]?.toISOString(),
        equipment: v.equipment,
        lastModelDay: !!v.lastModelDay,
      };
      if (!v.lastModelDay && (!body.periodFrom || !body.periodTo)) {
        message.error('Укажите период');
        return;
      }
      if (v.lastModelDay) {
        // backend computes the period from the latest model data; pass wall period as a fallback
        body.periodFrom ??= dayjs().subtract(1, 'day').toISOString();
        body.periodTo ??= dayjs().toISOString();
      }
      await reportsApi.create(body);
      message.success('Проект отчёта сформирован');
      setCreateOpen(false);
      void reports.reload();
    } finally {
      setCreating(false);
    }
  };

  const openView = async (r: Report) => {
    setView({ id: r.id, data: null });
    try {
      setView({ id: r.id, data: await reportsApi.get(r.id) });
    } catch {
      setView({ id: r.id, data: r as Record<string, unknown> });
    }
  };

  const approve = async (r: Report) => {
    await reportsApi.approve(r.id);
    message.success('Отчёт утверждён');
    void reports.reload();
  };

  const createWo = async () => {
    if (!woFor) return;
    const v = await woForm.validateFields();
    await reportsApi.createWorkOrder(woFor.id, {
      equipmentCode: v.equipmentCode,
      kind: v.kind,
      equipmentTestTypeId: v.kind === 'extra_test' ? v.equipmentTestTypeId : undefined,
      text: v.text,
      dueDate: v.dueDate.format('YYYY-MM-DD'),
    });
    message.success('Задание создано');
    setWoFor(null);
    void workOrders.reload();
  };

  const setWoStatus = async (w: WorkOrder, status: string) => {
    await reportsApi.setWorkOrderStatus(w.id, status);
    message.success('Статус задания изменён');
    void workOrders.reload();
  };

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }}>
      <Card
        title="Отчёты о состоянии оборудования"
        extra={
          <Space>
            <Button aria-label="Обновить" title="Обновить" icon={<ReloadOutlined />} onClick={() => reports.reload()} />
            <Button
              type="primary"
              icon={<PlusOutlined />}
              onClick={() => {
                form.setFieldsValue({ equipment: codes, lastModelDay: true, period: [dayjs().subtract(1, 'day'), dayjs()] });
                setCreateOpen(true);
              }}
            >
              Сформировать отчёт
            </Button>
          </Space>
        }
      >
        <Table<Report>
          size="small"
          rowKey="id"
          loading={reports.loading && !reports.data}
          dataSource={reports.data ?? []}
          pagination={{ pageSize: 10 }}
          scroll={{ x: 900 }}
          columns={[
            { title: '№', dataIndex: 'number', render: (v, r) => v ?? r.id },
            { title: 'Период', render: (_, r) => `${fmtDate(r.periodFrom)} — ${fmtDate(r.periodTo)}` },
            {
              title: 'Оборудование',
              dataIndex: 'equipment',
              render: (v) =>
                Array.isArray(v)
                  ? v.map((x) => eqLabel(typeof x === 'string' ? x : (x as { code?: string }).code ?? '')).join(', ')
                  : '—',
            },
            {
              title: 'Создан',
              render: (_, r) => (
                <>
                  {fmtTs(r.createdAt)}
                  <br />
                  <span style={{ color: 'rgba(0,0,0,.45)' }}>{r.createdBy ?? ''}</span>
                </>
              ),
            },
            {
              title: 'Статус',
              dataIndex: 'status',
              render: (s, r) => (
                <span>
                  <Tag color={REPORT_STATUS[s]?.color}>{REPORT_STATUS[s]?.text ?? s}</Tag>
                  {r.approvedAt && `${r.approvedBy ?? ''} ${fmtTs(r.approvedAt)}`}
                </span>
              ),
            },
            {
              title: '',
              render: (_, r) => (
                <Space size={4} wrap>
                  <Button size="small" onClick={() => openView(r)}>
                    Просмотр
                  </Button>
                  <Button size="small" icon={<FilePdfOutlined />} onClick={() => reportsApi.download(r.id, 'pdf')}>
                    PDF
                  </Button>
                  <Button size="small" icon={<FileWordOutlined />} onClick={() => reportsApi.download(r.id, 'docx')}>
                    DOCX
                  </Button>
                  {r.status !== 'approved' && (
                    <Popconfirm title="Утвердить отчёт?" onConfirm={() => approve(r)} okText="Да" cancelText="Нет">
                      <Button size="small" type="primary">
                        Утвердить
                      </Button>
                    </Popconfirm>
                  )}
                  <Button
                    size="small"
                    onClick={() => {
                      woForm.resetFields();
                      woForm.setFieldsValue({ kind: 'maintenance', dueDate: dayjs().add(14, 'day'), equipmentCode: codes[0] });
                      setWoFor(r);
                    }}
                  >
                    Задание на ТО
                  </Button>
                </Space>
              ),
            },
          ]}
        />
      </Card>

      <Card title="Задания на техническое обслуживание" extra={<Button aria-label="Обновить" title="Обновить" icon={<ReloadOutlined />} onClick={() => workOrders.reload()} />}>
        <Table<WorkOrder>
          size="small"
          rowKey="id"
          loading={workOrders.loading && !workOrders.data}
          dataSource={workOrders.data ?? []}
          pagination={{ pageSize: 10 }}
          scroll={{ x: 900 }}
          columns={[
            { title: '№', dataIndex: 'id', width: 60 },
            { title: 'Отчёт', dataIndex: 'reportId', render: (v) => v ?? '—' },
            { title: 'ТСН', dataIndex: 'equipmentCode', render: eqLabel },
            { title: 'Вид', dataIndex: 'kind', render: (k) => WO_KIND[k] ?? k },
            { title: 'Содержание', dataIndex: 'text' },
            { title: 'Срок', dataIndex: 'dueDate', render: fmtDate },
            {
              title: 'Статус',
              dataIndex: 'status',
              render: (s, r) => (
                <Select
                  size="small"
                  style={{ width: 150 }}
                  value={s}
                  onChange={(v) => setWoStatus(r, v)}
                  options={['issued', 'in_progress', 'done', 'cancelled']
                    .concat(s && !['issued', 'in_progress', 'done', 'cancelled'].includes(s) ? [s] : [])
                    .map((k) => ({ value: k, label: WO_STATUS[k]?.text ?? k }))}
                />
              ),
            },
          ]}
        />
      </Card>

      <Modal
        open={createOpen}
        title="Новый отчёт"
        onCancel={() => setCreateOpen(false)}
        onOk={create}
        okText="Сформировать"
        cancelText="Отмена"
        confirmLoading={creating}
      >
        <Form form={form} layout="vertical">
          <Form.Item name="equipment" label="Оборудование" rules={[{ required: true, message: 'Выберите оборудование' }]}>
            <Select mode="multiple" options={codes.map((c) => ({ value: c, label: eqLabel(c) }))} />
          </Form.Item>
          <Form.Item name="lastModelDay" valuePropName="checked">
            <Checkbox>Последние сутки модельного времени (демо-режим)</Checkbox>
          </Form.Item>
          <Form.Item name="period" label="Период (реальное время)">
            <DatePicker.RangePicker showTime format="DD.MM.YYYY HH:mm" style={{ width: '100%' }} />
          </Form.Item>
        </Form>
      </Modal>

      <Modal
        open={!!woFor}
        title={`Задание на ТО по отчёту ${woFor?.number ?? woFor?.id ?? ''}`}
        onCancel={() => setWoFor(null)}
        onOk={createWo}
        okText="Создать"
        cancelText="Отмена"
      >
        <Form form={woForm} layout="vertical">
          <Form.Item name="equipmentCode" label="Оборудование" rules={[{ required: true }]}>
            <Select options={codes.map((c) => ({ value: c, label: eqLabel(c) }))} />
          </Form.Item>
          <Form.Item name="kind" label="Вид задания" rules={[{ required: true }]}>
            <Select options={Object.entries(WO_KIND).map(([value, label]) => ({ value, label }))} />
          </Form.Item>
          {woKind === 'extra_test' && (
            <Form.Item name="equipmentTestTypeId" label="Испытание (перенос срока в графике)" rules={[{ required: true, message: 'Выберите испытание' }]}>
              <Select
                options={schedule
                  .filter((s) => !woEquipment || s.equipmentCode === woEquipment)
                  .map((s) => ({ value: s.id, label: `${eqLabel(s.equipmentCode)} — ${s.testTypeName} (срок ${fmtDate(s.nextDate)})` }))}
              />
            </Form.Item>
          )}
          <Form.Item name="text" label="Содержание" rules={[{ required: true, message: 'Опишите задание' }]}>
            <Input.TextArea rows={3} />
          </Form.Item>
          <Form.Item name="dueDate" label="Срок" rules={[{ required: true }]}>
            <DatePicker format="DD.MM.YYYY" />
          </Form.Item>
        </Form>
      </Modal>

      <Drawer
        open={!!view}
        width={Math.min(960, window.innerWidth)}
        title={`Отчёт о состоянии оборудования № ${view?.id ?? ''}`}
        onClose={() => setView(null)}
      >
        {view && !view.data && <Spin />}
        {view?.data && <ReportPreview data={view.data as Record<string, unknown>} />}
      </Drawer>
    </Space>
  );
}
