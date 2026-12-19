import { useEffect, useMemo, useState } from 'react';
import { Alert, Col, DatePicker, Divider, Form, Input, InputNumber, Modal, Row, Select, Typography } from 'antd';
import { Instrument, Protocol, ProtocolBody, ScheduleItem, TestParam, TestType, testsApi } from '../../api/endpoints';
import { dayjs, pickerTime, fromPicker, fmtDate } from '../../utils/format';
import { eqLabel, labLabel, paramName, unitLabel } from '../../utils/labels';

interface Props {
  open: boolean;
  onClose: () => void;
  onSaved: (p: Protocol | undefined) => void;
  schedule: ScheduleItem[];
  testTypes: TestType[];
  instruments: Instrument[];
  /** protocol to revise (prefill) */
  revise?: Protocol | null;
  /** preselected schedule row */
  preselect?: number | null;
}

function normText(p: TestParam, minKey: 'normMin' | 'min', maxKey: 'normMax' | 'max') {
  const lo = p[minKey];
  const hi = p[maxKey];
  if (lo == null && hi == null) return '';
  if (lo != null && hi != null) return `${lo} … ${hi}`;
  if (lo != null) return `≥ ${lo}`;
  return `≤ ${hi}`;
}

export default function ProtocolForm({ open, onClose, onSaved, schedule, testTypes, instruments, revise, preselect }: Props) {
  const [form] = Form.useForm();
  const [saving, setSaving] = useState(false);
  const ettId: number | undefined = Form.useWatch('equipmentTestTypeId', form);
  const instrumentId: number | undefined = Form.useWatch('instrumentId', form);

  const findTestType = (row?: ScheduleItem): TestType | undefined =>
    row ? testTypes.find((t) => t.code === row.testTypeCode) ?? testTypes.find((t) => t.name === row.testTypeName) : undefined;

  const row = schedule.find((s) => s.id === ettId);
  const tt = findTestType(row);

  // prefill on open
  useEffect(() => {
    if (!open) return;
    form.resetFields();
    if (!revise) {
      form.setFieldsValue({ equipmentTestTypeId: preselect ?? undefined, testDate: pickerTime() });
      return;
    }
    const fill = (p: Protocol) => {
      const sRow =
        schedule.find((s) => s.id === p.equipmentTestTypeId) ??
        schedule.find(
          (s) =>
            s.equipmentCode === p.equipmentCode &&
            (s.testTypeName === p.testTypeName || (p.testTypeCode && s.testTypeCode === p.testTypeCode)),
        );
      const results: Record<string, number | null> = {};
      (p.results ?? []).forEach((r) => (results[r.parameterCode] = r.value));
      const conditions: Record<string, number | null> = {};
      (p.conditions ?? []).forEach((r) => (conditions[r.parameterCode] = r.value));
      form.setFieldsValue({
        equipmentTestTypeId: sRow?.id ?? p.equipmentTestTypeId,
        testDate: p.testDate ? dayjs(p.testDate) : pickerTime(),
        instrumentId: p.instrumentId ?? undefined,
        results,
        conditions,
        sampleNo: p.sample?.sampleNo,
        takenAt: p.sample?.takenAt ? pickerTime(p.sample.takenAt) : undefined,
      });
    };
    fill(revise);
    if (!revise.results) {
      // list rows may not include values: load the full protocol
      testsApi
        .protocol(revise.id)
        .then((full) => full && fill({ ...revise, ...full }))
        .catch(() => {});
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open, revise, preselect]);

  const scheduleOptions = useMemo(
    () =>
      schedule.map((s) => ({
        value: s.id,
        label: `${eqLabel(s.equipmentCode)} — ${s.testTypeName ?? s.testTypeCode ?? ''}${s.laboratory ? ' (' + labLabel(s.laboratory) + ')' : ''}`,
      })),
    [schedule],
  );

  const submit = async () => {
    const v = await form.validateFields();
    const results = (tt?.resultParameters ?? [])
      .map((p) => ({ parameterCode: p.code, value: v.results?.[p.code] }))
      .filter((r) => r.value !== undefined && r.value !== null);
    const conditions = (tt?.conditionParameters ?? [])
      .map((p) => ({ parameterCode: p.code, value: v.conditions?.[p.code] }))
      .filter((r) => r.value !== undefined && r.value !== null);
    const body: ProtocolBody = {
      equipmentTestTypeId: v.equipmentTestTypeId,
      testDate: v.testDate.format('YYYY-MM-DD'),
      instrumentId: v.instrumentId,
      results,
      conditions,
    };
    if (tt?.requiresSample && v.sampleNo) {
      body.sample = {
        sampleNo: v.sampleNo,
        takenAt: fromPicker(v.takenAt ?? v.testDate).toISOString(),
      };
    }
    setSaving(true);
    try {
      const p = revise ? await testsApi.revise(revise.id, body) : await testsApi.create(body);
      onSaved(p);
    } finally {
      setSaving(false);
    }
  };

  const selectedInstrument = instruments.find((i) => i.id === instrumentId);

  return (
    <Modal
      open={open}
      title={revise ? `Исправление протокола ${revise.number ?? revise.id} (новая редакция)` : 'Ввод результатов испытания'}
      onCancel={onClose}
      onOk={submit}
      okText={revise ? 'Сохранить редакцию' : 'Создать протокол'}
      cancelText="Отмена"
      confirmLoading={saving}
      width={820}
      destroyOnHidden
    >
      <Form form={form} layout="vertical">
        <Row gutter={12}>
          <Col span={14}>
            <Form.Item name="equipmentTestTypeId" label="Оборудование и вид испытания" rules={[{ required: true, message: 'Выберите' }]}>
              <Select showSearch optionFilterProp="label" options={scheduleOptions} disabled={!!revise} placeholder="ТСН — вид испытания" />
            </Form.Item>
          </Col>
          <Col span={10}>
            <Form.Item name="testDate" label="Дата испытания" rules={[{ required: true, message: 'Укажите дату' }]}>
              <DatePicker format="DD.MM.YYYY" style={{ width: '100%' }} />
            </Form.Item>
          </Col>
        </Row>
        {tt && (
          <Typography.Paragraph type="secondary" style={{ marginTop: -8 }}>
            {tt.name}. {tt.regulation ? `Нормативный документ: ${tt.regulation}${tt.clause ? ', п. ' + tt.clause : ''}.` : ''}
            {row?.nextDate ? ` Срок по графику: ${fmtDate(row.nextDate)}.` : ''}
          </Typography.Paragraph>
        )}
        <Form.Item name="instrumentId" label="Средство измерений" rules={[{ required: true, message: 'Выберите средство измерений' }]}>
          <Select
            options={instruments.map((i) => ({
              value: i.id,
              label: `${i.name}${i.serialNo ? ' № ' + i.serialNo : ''} — поверка до ${fmtDate(i.verifiedUntil)}${i.expired ? ' (ПРОСРОЧЕНА)' : ''}`,
            }))}
          />
        </Form.Item>
        {selectedInstrument?.expired && (
          <Alert type="warning" showIcon style={{ marginBottom: 12 }} message="Поверка средства измерений просрочена — протокол получит замечание." />
        )}
        {!tt && <Alert type="info" showIcon message="Выберите оборудование и вид испытания, чтобы ввести результаты." />}
        {tt && (
          <>
            <Divider orientation="left" plain>
              Условия испытания
            </Divider>
            {(tt.conditionParameters ?? []).length === 0 && <Typography.Text type="secondary">Не требуются</Typography.Text>}
            <Row gutter={12}>
              {(tt.conditionParameters ?? []).map((p) => (
                <Col xs={24} sm={12} md={8} key={p.code}>
                  <Form.Item
                    name={['conditions', p.code]}
                    label={`${p.name ?? paramName(p.code)}${p.unit ? ', ' + unitLabel(p.unit) : ''}`}
                    extra={normText(p, 'min', 'max') ? `допустимо ${normText(p, 'min', 'max')}` : undefined}
                    rules={[{ required: true, message: 'Введите значение' }]}
                  >
                    <InputNumber style={{ width: '100%' }} decimalSeparator="," step={0.1} />
                  </Form.Item>
                </Col>
              ))}
            </Row>
            <Divider orientation="left" plain>
              Результаты измерений
            </Divider>
            <Row gutter={12}>
              {(tt.resultParameters ?? []).map((p) => (
                <Col xs={24} sm={12} md={8} key={p.code}>
                  <Form.Item
                    name={['results', p.code]}
                    label={`${p.name ?? paramName(p.code)}${p.unit ? ', ' + unitLabel(p.unit) : ''}`}
                    extra={normText(p, 'normMin', 'normMax') ? `норма ${normText(p, 'normMin', 'normMax')}` : undefined}
                    rules={[{ required: true, message: 'Введите значение' }]}
                  >
                    <InputNumber style={{ width: '100%' }} decimalSeparator="," step={0.01} />
                  </Form.Item>
                </Col>
              ))}
            </Row>
            {tt.requiresSample && (
              <>
                <Divider orientation="left" plain>
                  Проба
                </Divider>
                <Row gutter={12}>
                  <Col span={12}>
                    <Form.Item name="sampleNo" label="Номер пробы" rules={[{ required: true, message: 'Введите номер пробы' }]}>
                      <Input />
                    </Form.Item>
                  </Col>
                  <Col span={12}>
                    <Form.Item name="takenAt" label="Дата и время отбора">
                      <DatePicker showTime format="DD.MM.YYYY HH:mm [МСК]" style={{ width: '100%' }} />
                    </Form.Item>
                  </Col>
                </Row>
              </>
            )}
          </>
        )}
      </Form>
    </Modal>
  );
}
