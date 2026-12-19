// On-screen preview of a condition report: the same sections as the PDF/DOCX, with readable names.
import { Descriptions, Empty, Table, Tag, Typography } from 'antd';
import JsonView from './JsonView';
import { fmtDate, fmtNum, fmtTs, fmtMsk, LEVEL_TAG_COLORS } from '../utils/format';
import { eqLabel, fmtField, paramName, sourceLabel, statusLabel, woKindLabel } from '../utils/labels';

type Rec = Record<string, unknown>;
const arr = (v: unknown): Rec[] => (Array.isArray(v) ? (v as Rec[]) : []);

function Section({ title, base, children }: { title: string; base?: string; children: React.ReactNode }) {
  return (
    <div style={{ marginTop: 20 }}>
      <Typography.Title level={5} style={{ marginBottom: 8 }}>
        {title}{' '}
        {base && (
          <Typography.Text type="secondary" style={{ fontWeight: 'normal', fontSize: 12 }}>
            ({sourceLabel(base)})
          </Typography.Text>
        )}
      </Typography.Title>
      {children}
    </div>
  );
}

export default function ReportPreview({ data }: { data: Rec }) {
  const bases = Object.fromEntries(arr(data.timeBases).map((t) => [String(t.section), String(t.base)]));
  const status = statusLabel('report', data.status);
  const equipment = Array.isArray(data.equipment) ? (data.equipment as unknown[]).map(eqLabel).join(', ') : '—';
  return (
    <>
      <Descriptions size="small" bordered column={{ xs: 1, md: 2 }}>
        <Descriptions.Item label="Оборудование">{equipment}</Descriptions.Item>
        <Descriptions.Item label="Статус">
          <Tag color={status.color}>{status.text}</Tag> редакция {String(data.revision ?? 1)}
        </Descriptions.Item>
        <Descriptions.Item label="Период (реальное время)">
          {fmtDate(data.periodFrom)} — {fmtDate(data.periodTo)}
        </Descriptions.Item>
        <Descriptions.Item label="Период модели">
          {fmtDate(data.modelPeriodFrom)} — {fmtDate(data.modelPeriodTo)}
        </Descriptions.Item>
        <Descriptions.Item label="Сформирован">
          {fmtTs(data.createdAt ?? data.generatedAt)} · {fmtField('createdBy', data.createdBy)}
        </Descriptions.Item>
        <Descriptions.Item label="Утверждён">
          {data.approvedAt ? `${fmtTs(data.approvedAt)} · ${fmtField('approvedBy', data.approvedBy)}` : '—'}
        </Descriptions.Item>
      </Descriptions>

      <Section title="Состояние оборудования" base={bases.summary}>
        <Table
          size="small"
          pagination={false}
          rowKey={(r) => String(r.equipmentCode)}
          dataSource={arr(data.summary)}
          scroll={{ x: 800 }}
          columns={[
            { title: 'ТСН', render: (_, r) => <span title={String(r.equipmentName ?? '')}>{eqLabel(r.equipmentCode)}</span> },
            {
              title: 'Макс. θh, °C',
              align: 'right',
              render: (_, r) => (
                <span title={r.maxThetaHAt ? `в ${fmtMsk(r.maxThetaHAt)}` : undefined}>{fmtNum(r.maxThetaH, 1)}</span>
              ),
            },
            { title: 'Износ за период, мин', align: 'right', render: (_, r) => fmtNum(r.wearMin, 1) },
            { title: 'Остаточный ресурс, ч', align: 'right', render: (_, r) => fmtNum(r.remainingLifeH, 0) },
            { title: 'Остаточный ресурс, %', align: 'right', render: (_, r) => fmtNum(r.remainingLifePct, 2) },
            { title: 'Предупреждений', align: 'right', render: (_, r) => fmtNum(r.warningCount, 0) },
            {
              title: 'Макс. уровень',
              align: 'center',
              render: (_, r) => {
                const l = Number(r.maxWarningLevel ?? 0);
                return <Tag color={LEVEL_TAG_COLORS[Math.min(4, l)]}>{l || '—'}</Tag>;
              },
            },
            { title: 'Событий АСУ ТП', align: 'right', render: (_, r) => fmtNum(r.eventCount, 0) },
            { title: 'Сбоев ИС', align: 'right', render: (_, r) => fmtNum(r.failureCount, 0) },
          ]}
        />
      </Section>

      <Section title="Предупреждения" base={bases.warnings}>
        {arr(data.warnings).length ? (
          <Table
            size="small"
            pagination={false}
            rowKey={(r) => String(r.id)}
            dataSource={arr(data.warnings)}
            scroll={{ x: 800 }}
            columns={[
              { title: 'ТСН', render: (_, r) => eqLabel(r.equipmentCode) },
              {
                title: 'Ур.',
                render: (_, r) => <Tag color={LEVEL_TAG_COLORS[Math.min(4, Number(r.level) || 0)]}>{String(r.level)}</Tag>,
              },
              { title: 'Параметр', render: (_, r) => String(r.parameterName ?? paramName(r.parameterCode)) },
              { title: 'Значение', align: 'right', render: (_, r) => fmtNum(r.value, 2) },
              { title: 'Уставка', align: 'right', render: (_, r) => fmtNum(r.setpoint, 2) },
              { title: 'Возникло', render: (_, r) => fmtMsk(r.raisedAt) },
              { title: 'Статус', render: (_, r) => statusLabel('warning', r.status).text },
            ]}
          />
        ) : (
          <Typography.Text type="secondary">Предупреждений не было</Typography.Text>
        )}
      </Section>

      <Section title="События АСУ ТП" base={bases.events}>
        <JsonView data={arr(data.events)} />
      </Section>
      <Section title="Сбои информационной системы" base={bases.failures}>
        <JsonView data={arr(data.failures)} />
      </Section>
      <Section title="Протоколы испытаний" base={bases.protocols}>
        <JsonView data={arr(data.protocols)} />
      </Section>
      <Section title="Просроченные испытания" base={bases.overdueTests}>
        <JsonView data={arr(data.overdueTests)} hide={['testTypeCode']} />
      </Section>

      <Section title="Рекомендации">
        {arr(data.recommendations).length ? (
          <Table
            size="small"
            pagination={false}
            rowKey={(r, i) => `${r.equipmentCode}-${r.kind}-${String(r.text).slice(0, 20)}-${i}`}
            dataSource={arr(data.recommendations)}
            columns={[
              { title: 'ТСН', width: 80, render: (_, r) => eqLabel(r.equipmentCode) },
              { title: 'Вид', width: 220, render: (_, r) => woKindLabel(r.kind) },
              { title: 'Рекомендация', render: (_, r) => String(r.text ?? '') },
              { title: 'Основание', render: (_, r) => String(r.reason ?? '—') },
            ]}
          />
        ) : (
          <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="Рекомендаций нет" />
        )}
      </Section>

      <Section title="Задания на ТО">
        <JsonView data={arr(data.workOrders)} />
      </Section>
    </>
  );
}
