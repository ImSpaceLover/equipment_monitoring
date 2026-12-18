import { Collapse, Grid, List, Popover, Table, Tag, Typography } from 'antd';
import { QuestionCircleOutlined } from '@ant-design/icons';
import { fmtNum, LEVEL_TAG_COLORS } from '../utils/format';

/**
 * What the ML model (digital twin of the top-oil temperature) does and how to read its outputs.
 * Wording follows docs/spec/SPEC.md 6.2, 7 and docs/ML_REPORT.md.
 */

const LEVELS: { level: number; rule: string; meaning: string }[] = [
  { level: 0, rule: '|E| ≤ FIT', meaning: 'масло нагрето так, как ожидает модель' },
  { level: 1, rule: '|E| > FIT в 1 из последних 6 ч', meaning: 'единичное отклонение, возможна случайность' },
  { level: 2, rule: '|E| > FIT в 2–3 из последних 6 ч', meaning: 'отклонение повторяется' },
  { level: 3, rule: '|E| > FIT в 4–5 из последних 6 ч', meaning: 'устойчивое отклонение' },
  { level: 4, rule: '|E| > FIT во всех 6 ч или |E| > 2·FIT', meaning: 'постоянное или резкое отклонение' },
];

const OUTPUTS: { name: string; unit: string; meaning: string }[] = [
  {
    name: 'Прогноз θo',
    unit: '°C',
    meaning:
      'Какой должна быть средняя за час температура верхних слоёв масла исправного ТСН. Основа прогноза — тепловое состояние масла: уравнение МЭК 60076-7, которое непрерывно учитывает нагрузку, температуру воздуха и состояние дутья (поэтому после перегрузки модель знает, что масло ещё горячее); поправку к нему обучает ML-модель.',
  },
  { name: 'Измерено θo', unit: '°C', meaning: 'Фактическая средняя за тот же час температура по датчику верхних слоёв масла.' },
  {
    name: 'Расхождение E',
    unit: '°C',
    meaning:
      'E = измерено − прогноз. E > 0: масло горячее ожидаемого (охлаждение работает хуже, чем должно). E < 0: масло холоднее ожидаемого (проверьте датчик).',
  },
  {
    name: 'Порог FIT',
    unit: '°C',
    meaning:
      'Граница обычной ошибки прогноза: среднее |E| + 4 стандартных отклонения |E| на проверочной выборке при обучении. Пока |E| ≤ FIT, расхождение считается нормой.',
  },
  {
    name: 'Уровень расхождения',
    unit: '0–4',
    meaning: 'Сколько часов из последних 6 расхождение превышало FIT (таблица ниже). При уровне 1 и выше в ленте появляется предупреждение с источником «ML-модель».',
  },
  { name: 'Версия модели', unit: '', meaning: 'Дата и время обучения модели, которая дала результат.' },
];

export function MlExplainerBody({ fit }: { fit?: number | null }) {
  const narrow = !Grid.useBreakpoint().md;
  return (
    <div className="ml-explainer">
      <Typography.Paragraph>
        <strong>Назначение.</strong> ML-модель — цифровой двойник ТСН по температуре масла. Раз в час времени модели она
        предсказывает, какой должна быть температура верхних слоёв масла исправного ТСН в текущих условиях, и сравнивает
        прогноз с измерением. Если охлаждение работает нормально, измерение близко к прогнозу. Устойчивое расхождение
        означает, что ТСН нагревается не так, как раньше: например, дутьё отмечено включённым, но не охлаждает, или датчик
        показывает неверно.
      </Typography.Paragraph>
      <Typography.Paragraph>
        Модель не рассчитывает температуру наиболее нагретой точки и износ изоляции: это делает расчёт по МЭК 60076-7.
        ML-модель только обнаруживает отклонение от нормального поведения.
      </Typography.Paragraph>
      <Typography.Title level={5}>Результаты</Typography.Title>
      {narrow ? (
        <List
          size="small"
          dataSource={OUTPUTS}
          renderItem={(o) => (
            <List.Item style={{ display: 'block', paddingInline: 0 }}>
              <strong>{o.name}</strong>
              {o.unit && <Typography.Text type="secondary">, {o.unit}</Typography.Text>}
              <div>{o.meaning}</div>
            </List.Item>
          )}
        />
      ) : (
        <Table
          size="small"
          pagination={false}
          rowKey="name"
          dataSource={OUTPUTS}
          columns={[
            { title: 'Величина', dataIndex: 'name', width: 170, render: (v) => <strong>{v}</strong> },
            { title: 'Ед.', dataIndex: 'unit', width: 60 },
            { title: 'Что означает', dataIndex: 'meaning' },
          ]}
        />
      )}
      <Typography.Paragraph style={{ marginTop: 12 }}>
        <strong>Режимы порога.</strong> FIT можно задать двумя способами: «по формуле ТЗ» — среднее |E| + 4 стандартных
        отклонения |E| на проверочной выборке (режим по умолчанию), или «калиброванный» — порог подобран так, чтобы
        ложных срабатываний было не больше заданного числа в месяц (по умолчанию 0,5); это отклонение от формулы ТЗ,
        и он никогда не ниже её результата. Активный режим и порог видны в таблице моделей («Настройка» → «ML-модели»),
        выбранный режим — в окне переобучения.
      </Typography.Paragraph>
      <Typography.Title level={5} style={{ marginTop: 16 }}>
        Уровни расхождения
        {fit != null && (
          <Typography.Text type="secondary" style={{ fontWeight: 400, fontSize: 14 }}>
            {' '}
            (для этой модели FIT = {fmtNum(fit, 2)} °C)
          </Typography.Text>
        )}
      </Typography.Title>
      {narrow ? (
        <List
          size="small"
          dataSource={LEVELS}
          renderItem={(l) => (
            <List.Item style={{ display: 'block', paddingInline: 0 }}>
              <Tag color={LEVEL_TAG_COLORS[l.level]}>{l.level}</Tag> {l.rule}
              <div>{l.meaning}</div>
            </List.Item>
          )}
        />
      ) : (
        <Table
          size="small"
          pagination={false}
          rowKey="level"
          dataSource={LEVELS}
          columns={[
            { title: 'Уровень', dataIndex: 'level', width: 90, render: (l: number) => <Tag color={LEVEL_TAG_COLORS[l]}>{l}</Tag> },
            { title: 'Условие', dataIndex: 'rule' },
            { title: 'Что означает', dataIndex: 'meaning' },
          ]}
        />
      )}
      <Typography.Paragraph type="secondary" style={{ marginTop: 12, marginBottom: 0 }}>
        Пороги числа часов меняются в разделе «Настройка», вкладка уставок. Ограничения: модель обучена на синтетических
        данных, поэтому порог FIT очень мал (около 0,13 °C) и редкие предупреждения уровня 1 из-за шума измерения
        возможны. Первый результат после запуска или перерыва в данных больше 3 ч появляется через 4 ч. Качество
        модели показано в разделе «Настройка» → «ML-модели».
      </Typography.Paragraph>
    </div>
  );
}

/** Collapsed "how to read" panel placed above ML charts. */
export function MlExplainerPanel({ fit, defaultOpen = false }: { fit?: number | null; defaultOpen?: boolean }) {
  return (
    <Collapse
      size="small"
      defaultActiveKey={defaultOpen ? ['ml'] : []}
      style={{ marginBottom: 12 }}
      items={[{ key: 'ml', label: 'Что делает ML-модель и как читать её результаты', children: <MlExplainerBody fit={fit} /> }]}
    />
  );
}

/** Short popover next to ML values on cards and in the warnings feed. */
export function MlInfo({ fit }: { fit?: number | null }) {
  return (
    <Popover
      title="ML-модель температуры масла"
      trigger={['hover', 'click']}
      content={
        <div style={{ maxWidth: 340 }}>
          <p style={{ marginTop: 0 }}>
            Прогнозирует температуру верхних слоёв масла исправного ТСН по нагрузке, температуре воздуха, РПН и дутью.
          </p>
          <p>
            <strong>E</strong> = измерено − прогноз, °C. E &gt; 0 — масло горячее ожидаемого.
          </p>
          <p>
            <strong>FIT</strong>
            {fit != null ? ` = ${fmtNum(fit, 2)} °C` : ''} — обычная ошибка прогноза; |E| ≤ FIT — норма.
          </p>
          <p style={{ marginBottom: 0 }}>
            <strong>Уровень 0–4</strong> — сколько часов из последних 6 |E| превышало FIT (4 — все 6 ч или |E| &gt; 2·FIT).
          </p>
        </div>
      }
    >
      <QuestionCircleOutlined
        role="button"
        tabIndex={0}
        aria-label="Что показывает ML-модель"
        onClick={(e) => e.stopPropagation()}
        style={{ color: 'rgba(0,0,0,.45)', cursor: 'help' }}
      />
    </Popover>
  );
}
