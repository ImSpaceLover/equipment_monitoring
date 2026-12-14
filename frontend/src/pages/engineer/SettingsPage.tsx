import { useEffect, useRef, useState } from 'react';
import { Alert, App, Button, Card, Col, Form, Input, InputNumber, Modal, Row, Select, Space, Table, Tabs, Tag, Typography } from 'antd';
import { ExperimentOutlined, ReloadOutlined } from '@ant-design/icons';
import {
  collectorApi,
  diagApi,
  Equipment,
  mlApi,
  PassportValue,
  processingApi,
  ValidityRule,
  WarningRule,
} from '../../api/endpoints';
import { usePolling } from '../../hooks/usePolling';
import JsonView from '../../components/JsonView';
import Markdown from '../../components/Markdown';
import { fmtDate, fmtNum, fmtTs } from '../../utils/format';

interface FieldDef {
  name: string;
  label: string;
  text?: boolean;
}

/** Modal with numeric (or text) fields for editing one row. */
function EditModal({
  title,
  fields,
  initial,
  open,
  onCancel,
  onSave,
}: {
  title: string;
  fields: FieldDef[];
  initial: Record<string, unknown> | null;
  open: boolean;
  onCancel: () => void;
  onSave: (v: Record<string, unknown>) => Promise<void>;
}) {
  const [form] = Form.useForm();
  const [saving, setSaving] = useState(false);
  useEffect(() => {
    if (open) {
      form.resetFields();
      form.setFieldsValue(initial ?? {});
    }
  }, [open, initial, form]);
  return (
    <Modal
      open={open}
      title={title}
      onCancel={onCancel}
      okText="Сохранить"
      cancelText="Отмена"
      confirmLoading={saving}
      onOk={async () => {
        const v = await form.validateFields();
        setSaving(true);
        try {
          await onSave(v);
        } finally {
          setSaving(false);
        }
      }}
    >
      <Form form={form} layout="vertical">
        {fields.map((f) => (
          <Form.Item key={f.name} name={f.name} label={f.label}>
            {f.text ? <Input /> : <InputNumber style={{ width: '100%' }} decimalSeparator="," />}
          </Form.Item>
        ))}
      </Form>
    </Modal>
  );
}

function EquipmentTab() {
  const { message } = App.useApp();
  const equipment = usePolling(() => collectorApi.equipment(), null);
  const [code, setCode] = useState<string | null>(null);
  const passport = usePolling(() => (code ? collectorApi.passport(code) : Promise.resolve([])), null, [code]);
  const [edit, setEdit] = useState<PassportValue | null>(null);
  useEffect(() => {
    if (!code && equipment.data?.length) setCode(equipment.data[0].code);
  }, [equipment.data, code]);
  return (
    <Row gutter={16}>
      <Col xs={24} xl={9}>
        <Table<Equipment>
          size="small"
          rowKey="code"
          loading={equipment.loading}
          dataSource={equipment.data ?? []}
          pagination={false}
          onRow={(r) => ({ onClick: () => setCode(r.code), style: { cursor: 'pointer', background: r.code === code ? '#e6f4ff' : undefined } })}
          columns={[
            { title: 'Код', dataIndex: 'code' },
            { title: 'Наименование', dataIndex: 'name' },
            { title: 'Место', dataIndex: 'location' },
            { title: 'Состояние', dataIndex: 'status' },
          ]}
        />
      </Col>
      <Col xs={24} xl={15}>
        <Typography.Title level={5}>Паспортные данные {code ?? ''}</Typography.Title>
        <Table<PassportValue>
          size="small"
          rowKey="parameterCode"
          loading={passport.loading}
          dataSource={passport.data ?? []}
          pagination={false}
          columns={[
            { title: 'Код', dataIndex: 'parameterCode', render: (v) => <span className="mono">{v}</span> },
            { title: 'Параметр', dataIndex: 'name' },
            { title: 'Значение', align: 'right', render: (_, r) => (r.valueNum != null ? fmtNum(r.valueNum, 4) : r.valueText ?? '—') },
            { title: 'Ед.', dataIndex: 'unit' },
            { title: 'Действует с', dataIndex: 'validFrom', render: fmtDate },
            { title: 'Источник', dataIndex: 'source' },
            { title: '', render: (_, r) => <Button size="small" onClick={() => setEdit(r)}>Изменить</Button> },
          ]}
        />
      </Col>
      <EditModal
        open={!!edit}
        title={`${edit?.name ?? edit?.parameterCode ?? ''} — ${code}`}
        fields={[{ name: 'value', label: `Новое значение${edit?.unit ? ', ' + edit.unit : ''}`, text: edit?.valueNum == null && edit?.valueText != null }]}
        initial={edit ? { value: edit.valueNum ?? edit.valueText } : null}
        onCancel={() => setEdit(null)}
        onSave={async (v) => {
          if (!edit || !code) return;
          await collectorApi.setPassport(code, edit.parameterCode, v.value as number | string);
          message.success('Значение сохранено (новая запись с датой действия)');
          setEdit(null);
          void passport.reload();
        }}
      />
    </Row>
  );
}

function ParametersTab() {
  const params = usePolling(() => collectorApi.parameters(), null);
  return (
    <Table
      size="small"
      rowKey={(r) => r.code}
      loading={params.loading}
      dataSource={params.data ?? []}
      pagination={{ pageSize: 20 }}
      columns={[
        { title: 'Код', dataIndex: 'code', render: (v) => <span className="mono">{v}</span> },
        { title: 'Наименование', dataIndex: 'name' },
        { title: 'Ед.', dataIndex: 'unit' },
        { title: 'Вид', dataIndex: 'kind', render: (v) => (v ? <Tag>{v}</Tag> : '—') },
        { title: 'Тип данных', dataIndex: 'dataType' },
      ]}
    />
  );
}

function ValidityTab() {
  const { message } = App.useApp();
  const rules = usePolling(() => processingApi.validityRules(), null);
  const [edit, setEdit] = useState<ValidityRule | null>(null);
  return (
    <>
      <Table<ValidityRule>
        size="small"
        rowKey="id"
        loading={rules.loading}
        dataSource={rules.data ?? []}
        pagination={false}
        columns={[
          { title: 'Тип', render: (_, r) => r.equipmentTypeCode ?? r.typeCode ?? '—' },
          { title: 'Параметр', render: (_, r) => r.parameterName ?? r.parameterCode },
          { title: 'Мин.', dataIndex: 'minValue', align: 'right', render: (v) => fmtNum(v, 2) },
          { title: 'Макс.', dataIndex: 'maxValue', align: 'right', render: (v) => fmtNum(v, 2) },
          { title: 'Макс. скорость, /мин', dataIndex: 'maxRatePerMin', align: 'right', render: (v) => fmtNum(v, 2) },
          { title: 'Залипание, ч', dataIndex: 'stuckHours', align: 'right', render: (v) => fmtNum(v, 2) },
          { title: 'Основание', render: (_, r) => [r.regulation, r.clause].filter(Boolean).join(', п. ') || '—' },
          { title: '', render: (_, r) => <Button size="small" onClick={() => setEdit(r)}>Изменить</Button> },
        ]}
      />
      <EditModal
        open={!!edit}
        title={`Правило достоверности: ${edit?.parameterName ?? edit?.parameterCode ?? ''}`}
        fields={[
          { name: 'minValue', label: 'Минимум' },
          { name: 'maxValue', label: 'Максимум' },
          { name: 'maxRatePerMin', label: 'Максимальная скорость изменения, ед./мин' },
          { name: 'stuckHours', label: 'Залипание, ч' },
        ]}
        initial={edit}
        onCancel={() => setEdit(null)}
        onSave={async (v) => {
          if (!edit) return;
          await processingApi.updateValidityRule(edit.id, v as never);
          message.success('Правило сохранено');
          setEdit(null);
          void rules.reload();
        }}
      />
    </>
  );
}

function SetpointsTab() {
  const { message } = App.useApp();
  const rules = usePolling(() => diagApi.rules(), null);
  const [edit, setEdit] = useState<WarningRule | null>(null);
  return (
    <>
      <Table<WarningRule>
        size="small"
        rowKey="id"
        loading={rules.loading}
        dataSource={rules.data ?? []}
        pagination={false}
        columns={[
          { title: 'Параметр', render: (_, r) => r.parameterName ?? r.parameterCode },
          { title: 'Код', dataIndex: 'parameterCode', render: (v) => <span className="mono">{v}</span> },
          { title: 'Уровень', dataIndex: 'level', align: 'right' },
          { title: 'Условие', dataIndex: 'comparison' },
          { title: 'Уставка', dataIndex: 'threshold', align: 'right', render: (v) => fmtNum(v, 2) },
          { title: 'Выдержка, ч', dataIndex: 'holdHours', align: 'right', render: (v) => fmtNum(v, 1) },
          { title: 'Сброс, ч', dataIndex: 'resetHours', align: 'right', render: (v) => fmtNum(v, 1) },
          { title: 'Основание', render: (_, r) => [r.regulation, r.clause].filter(Boolean).join(', п. ') || '—' },
          { title: '', render: (_, r) => <Button size="small" onClick={() => setEdit(r)}>Изменить</Button> },
        ]}
      />
      <EditModal
        open={!!edit}
        title={`Уставка: ${edit?.parameterName ?? edit?.parameterCode ?? ''}, уровень ${edit?.level ?? ''}`}
        fields={[
          { name: 'threshold', label: 'Уставка' },
          { name: 'holdHours', label: 'Выдержка, ч' },
          { name: 'resetHours', label: 'Полный сброс, ч' },
        ]}
        initial={edit}
        onCancel={() => setEdit(null)}
        onSave={async (v) => {
          if (!edit) return;
          await diagApi.updateRule(edit.id, v as never);
          message.success('Уставка сохранена');
          setEdit(null);
          void rules.reload();
        }}
      />
    </>
  );
}

function extractMarkdown(r: unknown): string | null {
  if (typeof r === 'string') return r;
  if (r && typeof r === 'object') {
    const o = r as Record<string, unknown>;
    if (typeof o.markdown === 'string') return o.markdown;
    if (typeof o.report === 'string') return o.report;
  }
  return null;
}

function MlTab() {
  const { message } = App.useApp();
  const models = usePolling(() => mlApi.models(), null);
  const report = usePolling(() => mlApi.report(), null);
  const [tsn, setTsn] = useState<string | undefined>(undefined);
  const [job, setJob] = useState<Record<string, unknown> | null>(null);
  const timer = useRef<ReturnType<typeof setInterval>>();

  useEffect(() => () => clearInterval(timer.current), []);

  const train = async () => {
    const res = await mlApi.train(tsn);
    setJob(res ?? {});
    message.info('Обучение запущено');
    const jobId = res && (res.jobId ?? res.id ?? res.job_id);
    clearInterval(timer.current);
    if (!jobId) return;
    timer.current = setInterval(async () => {
      try {
        const st = await mlApi.job(String(jobId));
        setJob(st);
        const s = String(st?.status ?? '').toLowerCase();
        if (['done', 'finished', 'completed', 'success', 'succeeded', 'failed', 'error'].includes(s)) {
          clearInterval(timer.current);
          if (s.startsWith('fail') || s === 'error') message.error('Обучение завершилось с ошибкой');
          else message.success('Модель обучена и активирована');
          void models.reload();
          void report.reload();
        }
      } catch {
        /* keep polling */
      }
    }, 2000);
  };

  const modelList = Array.isArray(models.data)
    ? (models.data as Record<string, unknown>[])
    : models.data && typeof models.data === 'object' && Array.isArray((models.data as Record<string, unknown>).models)
      ? ((models.data as Record<string, unknown>).models as Record<string, unknown>[])
      : null;
  const md = extractMarkdown(report.data);
  const metrics =
    report.data && typeof report.data === 'object'
      ? Object.fromEntries(Object.entries(report.data as Record<string, unknown>).filter(([k]) => k !== 'markdown'))
      : null;

  return (
    <Space direction="vertical" style={{ width: '100%' }} size="middle">
      <Card
        size="small"
        title="Активные ML-модели"
        extra={
          <Space>
            <Select
              allowClear
              placeholder="все ТСН"
              style={{ width: 130 }}
              value={tsn}
              onChange={setTsn}
              options={['TSN-1', 'TSN-2'].map((c) => ({ value: c, label: c }))}
            />
            <Button type="primary" icon={<ExperimentOutlined />} onClick={train}>
              Переобучить ML-модель
            </Button>
            <Button icon={<ReloadOutlined />} onClick={() => models.reload()} />
          </Space>
        }
      >
        {job && (
          <Alert
            style={{ marginBottom: 12 }}
            type={String(job.status ?? '').toLowerCase().startsWith('fail') ? 'error' : 'info'}
            showIcon
            message={`Задание обучения ${String(job.jobId ?? job.id ?? '')}: ${String(job.status ?? 'запущено')}`}
            description={<JsonView data={job} />}
          />
        )}
        {modelList ? (
          <Table
            size="small"
            rowKey={(r, i) => String(r.id ?? r.version ?? i)}
            dataSource={modelList}
            pagination={false}
            columns={[
              { title: 'ТСН', render: (_, r) => String(r.equipmentId ?? r.equipmentCode ?? r.tsn ?? '—') },
              { title: 'Версия', render: (_, r) => String(r.version ?? r.modelVersion ?? '—') },
              { title: 'Алгоритм', render: (_, r) => String(r.algorithm ?? r.algo ?? '—') },
              { title: 'Обучена', render: (_, r) => fmtTs(r.trainedAt ?? r.createdAt) },
              { title: 'FIT', align: 'right', render: (_, r) => fmtNum(r.fit, 3) },
              { title: 'Активна', render: (_, r) => (r.isActive ?? r.active ? <Tag color="green">да</Tag> : <Tag>нет</Tag>) },
              { title: 'Метрики', render: (_, r) => (r.metrics ? <span className="mono">{JSON.stringify(r.metrics)}</span> : '—') },
            ]}
          />
        ) : (
          <JsonView data={models.data ?? null} />
        )}
      </Card>
      <Card size="small" title="Отчёт о качестве обучения" extra={<Button icon={<ReloadOutlined />} onClick={() => report.reload()} />}>
        {md && <Markdown text={md} />}
        {metrics && Object.keys(metrics).length > 0 && <JsonView data={metrics} />}
        {!md && !metrics && <Typography.Text type="secondary">Отчёт недоступен</Typography.Text>}
      </Card>
    </Space>
  );
}

export default function SettingsPage() {
  return (
    <Card title="Настройка справочников">
      <Tabs
        destroyInactiveTabPane
        items={[
          { key: 'equipment', label: 'Оборудование', children: <EquipmentTab /> },
          { key: 'parameters', label: 'Параметры', children: <ParametersTab /> },
          { key: 'validity', label: 'Правила достоверности', children: <ValidityTab /> },
          { key: 'setpoints', label: 'Уставки предупреждений', children: <SetpointsTab /> },
          { key: 'ml', label: 'ML-модель', children: <MlTab /> },
        ]}
      />
    </Card>
  );
}
