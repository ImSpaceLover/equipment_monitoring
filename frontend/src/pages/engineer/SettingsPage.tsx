import { MlExplainerPanel } from '../../components/MlExplainer';
import { useEffect, useRef, useState } from 'react';
import { Alert, App, Button, Card, Col, Collapse, Form, Input, InputNumber, Modal, Row, Select, Space, Table, Tabs, Tag, Tooltip, Typography } from 'antd';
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
import Markdown from '../../components/Markdown';
import { fmtDate, fmtNum, fmtTs } from '../../utils/format';
import {
  COOLING_NAMES,
  eqLabel,
  fitModeLabel,
  FIT_MODES,
  loadActionLabel,
  loadReasonLabel,
  modelVersionLabel,
  paramName,
  paramUnit,
  sourceLabel,
  statusLabel,
  unitLabel,
} from '../../utils/labels';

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
          scroll={{ x: 480 }}
          onRow={(r) => ({ onClick: () => setCode(r.code), style: { cursor: 'pointer', background: r.code === code ? '#e6f4ff' : undefined } })}
          columns={[
            { title: 'ТСН', dataIndex: 'code', render: eqLabel, width: 70 },
            { title: 'Наименование', dataIndex: 'name' },
            { title: 'Расположение', dataIndex: 'location' },
            {
              title: 'Состояние',
              dataIndex: 'status',
              render: (v) => <Tag color={statusLabel('equipment', v).color}>{statusLabel('equipment', v).text}</Tag>,
            },
          ]}
        />
      </Col>
      <Col xs={24} xl={15}>
        <Typography.Title level={5}>Паспортные данные {code ? eqLabel(code) : ''}</Typography.Title>
        <Table<PassportValue>
          size="small"
          rowKey="parameterCode"
          loading={passport.loading}
          dataSource={passport.data ?? []}
          pagination={false}
          scroll={{ x: 640 }}
          columns={[
            { title: 'Параметр', render: (_, r) => symbols(r.name ?? r.parameterName ?? paramName(r.parameterCode)) },
            {
              title: 'Значение',
              align: 'right',
              render: (_, r) =>
                r.valueNum != null ? fmtNum(r.valueNum, 4) : r.valueText ? COOLING_NAMES[r.valueText] ?? r.valueText : '—',
            },
            { title: 'Ед.', render: (_, r) => (r.unit ? unitLabel(r.unit) : paramUnit(r.parameterCode)) },
            { title: 'Действует с', dataIndex: 'validFrom', render: fmtDate },
            { title: 'Источник', dataIndex: 'source', render: sourceLabel },
            { title: '', render: (_, r) => <Button size="small" onClick={() => setEdit(r)}>Изменить</Button> },
          ]}
        />
      </Col>
      <EditModal
        open={!!edit}
        title={`${edit?.name ?? edit?.parameterName ?? paramName(edit?.parameterCode)} — ${eqLabel(code)}`}
        fields={[{ name: 'value', label: `Новое значение${edit?.unit ? ', ' + unitLabel(edit.unit) : ''}`, text: edit?.valueNum == null && edit?.valueText != null }]}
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

const PARAM_KINDS: Record<string, string> = {
  measured: 'измеряемый',
  calculated: 'расчётный',
  passport: 'паспортный',
  test: 'результат испытания',
  condition: 'условие испытания',
};
const DATA_TYPES: Record<string, string> = { numeric: 'число', boolean: 'да / нет', text: 'текст' };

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
        { title: 'Наименование', dataIndex: 'name', render: (v, r) => v ?? paramName(r.code) },
        { title: 'Ед.', dataIndex: 'unit', render: unitLabel },
        { title: 'Вид', dataIndex: 'kind', render: (v) => (v ? <Tag>{PARAM_KINDS[v] ?? v}</Tag> : '—') },
        { title: 'Тип данных', dataIndex: 'dataType', render: (v) => DATA_TYPES[v] ?? v ?? '—' },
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
          { title: 'Параметр', render: (_, r) => r.parameterName ?? paramName(r.parameterCode) },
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
          { title: 'Параметр', render: (_, r) => r.parameterName ?? paramName(r.parameterCode) },
          { title: 'Уровень', dataIndex: 'level', align: 'right' },
          { title: 'Условие', dataIndex: 'comparison', render: (v) => ({ '>=': '≥', '<=': '≤' })[v as string] ?? v },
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

/** Quality of each TSN model against the targets of spec section 7.2. */
function QualityTable({ report }: { report: Record<string, unknown> }) {
  const models = (report.models ?? {}) as Record<string, Record<string, unknown>>;
  const codes = Object.keys(models);
  if (!codes.length) return null;
  const get = (code: string, path: string[]): unknown =>
    path.reduce<unknown>((o, k) => (o && typeof o === 'object' ? (o as Record<string, unknown>)[k] : undefined), models[code]);
  const rows: { key: string; name: string; target: string; value: (c: string) => string; ok?: (c: string) => boolean }[] = [
    {
      key: 'mae',
      name: 'Средняя ошибка прогноза температуры масла (MAE), °C',
      target: '≤ 1,5',
      value: (c) => fmtNum(get(c, ['test', 'mae']), 3),
      ok: (c) => Number(get(c, ['test', 'mae'])) <= 1.5,
    },
    {
      key: 'iec',
      name: 'Та же ошибка у расчёта по МЭК 60076-7 (для сравнения), °C',
      target: '—',
      value: (c) => fmtNum(get(c, ['iec_test', 'mae']), 2),
    },
    {
      key: 'recall',
      name: 'Доля обнаруженных отказов охлаждения',
      target: '≥ 90 %',
      value: (c) => `${fmtNum(Number(get(c, ['detection', 'recall'])) * 100, 0)} %`,
      ok: (c) => Number(get(c, ['detection', 'recall'])) >= 0.9,
    },
    {
      key: 'delay',
      name: 'Средняя задержка обнаружения, ч',
      target: '—',
      value: (c) => fmtNum(get(c, ['detection', 'delay_mean_h']), 1),
    },
    {
      key: 'fa',
      name: 'Ложных срабатываний в месяц',
      target: '≤ 1',
      value: (c) => fmtNum(get(c, ['detection', 'false_alarms_per_month']), 2),
      ok: (c) => Number(get(c, ['detection', 'false_alarms_per_month'])) <= 1,
    },
    {
      key: 'fa2',
      name: 'Ложных срабатываний в месяц вне перегрузок',
      target: '—',
      value: (c) => fmtNum(get(c, ['detection', 'false_alarms_per_month_outside_overload']), 2),
    },
  ];
  return (
    <Table
      size="small"
      rowKey="key"
      pagination={false}
      dataSource={rows}
      scroll={{ x: 700 }}
      columns={[
        { title: 'Показатель', dataIndex: 'name' },
        { title: 'Цель', dataIndex: 'target', align: 'center', width: 90 },
        ...codes.map((c) => ({
          title: eqLabel(c),
          align: 'right' as const,
          width: 140,
          render: (_: unknown, r: (typeof rows)[number]) => {
            const v = r.value(c);
            if (!r.ok) return v;
            return r.ok(c) ? (
              <Tag color="green">{v}</Tag>
            ) : (
              <Tooltip title="Цель не достигнута, см. «Известные ограничения» в README">
                <Tag color="red">{v}</Tag>
              </Tooltip>
            );
          },
        })),
      ]}
    />
  );
}

function MlTab() {
  const { message } = App.useApp();
  const models = usePolling(() => mlApi.models(), null);
  const report = usePolling(() => mlApi.report(), null);
  const [tsn, setTsn] = useState<string | undefined>(undefined);
  const [job, setJob] = useState<Record<string, unknown> | null>(null);
  const [trainOpen, setTrainOpen] = useState(false);
  const [fitMode, setFitMode] = useState<string>('spec');
  const timer = useRef<ReturnType<typeof setInterval>>();

  useEffect(() => () => clearInterval(timer.current), []);

  const train = async () => {
    setTrainOpen(false);
    const res = await mlApi.train(tsn, fitMode);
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

  const openTrain = () => {
    // default threshold mode = the server's current mode of the selected TSN (GET /ml/model)
    const row = modelList?.find((m) => !tsn || String(m.equipmentId ?? m.equipmentCode ?? m.tsn) === tsn);
    setFitMode(row && row.fitMode ? String(row.fitMode) : 'spec');
    setTrainOpen(true);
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
      <MlExplainerPanel defaultOpen />
      <Card
        size="small"
        title="Активные ML-модели"
        extra={
          <Space wrap>
            <Select
              allowClear
              placeholder="все ТСН"
              style={{ width: 130 }}
              value={tsn}
              onChange={setTsn}
              options={['TSN-1', 'TSN-2'].map((c) => ({ value: c, label: eqLabel(c) }))}
            />
            <Button type="primary" icon={<ExperimentOutlined />} onClick={openTrain}>
              Переобучить ML-модель
            </Button>
            <Button aria-label="Обновить" title="Обновить" icon={<ReloadOutlined />} onClick={() => models.reload()} />
          </Space>
        }
      >
        {job && (
          <Alert
            style={{ marginBottom: 12 }}
            type={String(job.status ?? '').toLowerCase().startsWith('fail') ? 'error' : 'info'}
            showIcon
            message={`Обучение ML-модели: ${statusLabel('job', String(job.status ?? 'queued').toLowerCase()).text}`}
            description={job.error ? String(job.error) : undefined}
          />
        )}
        {modelList ? (
          <Table
            size="small"
            rowKey={(r) => String(r.id ?? r.version)}
            dataSource={modelList}
            pagination={false}
            scroll={{ x: 1000 }}
            columns={[
              { title: 'ТСН', render: (_, r) => eqLabel(r.equipmentId ?? r.equipmentCode ?? r.tsn) },
              { title: 'Версия', render: (_, r) => modelVersionLabel(r.version ?? r.modelVersion) },
              { title: 'Алгоритм', render: (_, r) => String(r.modelName ?? r.algorithm ?? '—') },
              {
                title: 'Обучающие данные',
                render: (_, r) => {
                  const src = (r.source ?? {}) as Record<string, unknown>;
                  return `${sourceLabel(src.source)}, ${fmtDate(r.trainFrom)} — ${fmtDate(r.trainTo)}`;
                },
              },
              {
                title: 'Порог FIT, °C',
                align: 'right',
                render: (_, r) => {
                  const mode = String(r.fitMode ?? 'spec');
                  const dbm = (r.detectionByMode ?? {}) as Record<string, Record<string, number>>;
                  const other = mode === 'calibrated' ? 'spec' : 'calibrated';
                  const otherFit = mode === 'calibrated' ? r.fitSpec : r.fitCalibrated;
                  const otherFa = dbm[other]?.false_alarms_per_month;
                  const tip =
                    otherFit != null || otherFa != null
                      ? `${fitModeLabel(other)}: ${otherFit != null ? `${fmtNum(otherFit, 2)} °C` : '—'}` +
                        (otherFa != null ? `; ложных срабатываний ${fmtNum(otherFa, 2)}/мес` : '')
                      : undefined;
                  const cell = <span>{fmtNum(r.fitThreshold ?? r.fit, 2)} ({fitModeLabel(mode)})</span>;
                  return tip ? <Tooltip title={tip}>{cell}</Tooltip> : cell;
                },
              },
              {
                title: 'При запуске',
                render: (_, r) => {
                  if (!r.loadAction) return '—';
                  const action = loadActionLabel(r.loadAction);
                  const reason = r.loadReason ? loadReasonLabel(r.loadReason) : undefined;
                  const cell = <span>{action}</span>;
                  return reason ? <Tooltip title={reason}>{cell}</Tooltip> : cell;
                },
              },
              {
                title: 'Ошибка MAE, °C',
                align: 'right',
                render: (_, r) => fmtNum((r.test as Record<string, unknown> | undefined)?.mae, 3),
              },
              {
                title: 'Обнаружение отказов',
                align: 'right',
                render: (_, r) => {
                  const d = r.detection as Record<string, number> | undefined;
                  return d?.recall != null ? `${fmtNum(d.recall * 100, 0)} %` : '—';
                },
              },
              {
                title: 'Ложных срабатываний в месяц',
                align: 'right',
                render: (_, r) => fmtNum((r.detection as Record<string, unknown> | undefined)?.false_alarms_per_month, 1),
              },
              { title: 'Обучена', render: (_, r) => fmtTs(r.trainedAt ?? r.createdAt) },
              { title: 'Активна', render: (_, r) => (r.isActive ?? r.active ? <Tag color="green">да</Tag> : <Tag>нет</Tag>) },
            ]}
          />
        ) : (
          <Typography.Text type="secondary">Нет обученных моделей</Typography.Text>
        )}
      </Card>
      <Card size="small" title="Отчёт о качестве обучения" extra={<Button aria-label="Обновить" title="Обновить" icon={<ReloadOutlined />} onClick={() => report.reload()} />}>
        {metrics && <QualityTable report={metrics} />}
        {md && (
          <Collapse
            style={{ marginTop: 12 }}
            items={[{ key: 'md', label: 'Полный текст отчёта (docs/ML_REPORT.md)', children: <Markdown text={md} /> }]}
          />
        )}
        {!md && !metrics && <Typography.Text type="secondary">Отчёт недоступен</Typography.Text>}
      </Card>
      <Modal
        title="Переобучить ML-модель"
        open={trainOpen}
        okText="Обучить"
        cancelText="Отмена"
        onOk={train}
        onCancel={() => setTrainOpen(false)}
      >
        <Space direction="vertical" style={{ width: '100%' }} size="small">
          <Typography.Text>
            ТСН: {tsn ? eqLabel(tsn) : 'все активные'}; данные — синтетические, 365 дней.
          </Typography.Text>
          <div>
            <Typography.Text strong>Порог FIT</Typography.Text>
            <Select
              style={{ width: '100%', marginTop: 4 }}
              value={fitMode}
              onChange={setFitMode}
              options={Object.entries(FIT_MODES).map(([value, label]) => ({ value, label }))}
            />
            <Typography.Text type="secondary" style={{ fontSize: 12 }}>
              «по формуле ТЗ» — mean(|E|) + 4·std(|E|) на проверочной выборке; «калиброванный» — порог,
              при котором ложных срабатываний не больше целевого числа в месяц (отклонение от ТЗ,
              docs/DECISIONS.md пункт 60). По умолчанию — текущий режим сервера.
            </Typography.Text>
          </div>
        </Space>
      </Modal>
    </Space>
  );
}

/** formula symbols stored as plain text, e.g. H*g_r → H·gr */
const symbols = (s: string) => s.replace(/H\*g_r/g, 'H·gr');

export default function SettingsPage() {
  return (
    <Card title="Настройка справочников">
      <Tabs
        destroyOnHidden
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
