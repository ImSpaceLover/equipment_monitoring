import { MlInfo } from '../../components/MlExplainer';
import { Button, Card, Col, Progress, Row, Space, Statistic, Tag, Tooltip, Typography } from 'antd';
import { CalculatorOutlined } from '@ant-design/icons';
import { EquipmentState } from '../../api/endpoints';
import { fmtNum, fmtMsk, LEVEL_COLORS, LEVEL_TAG_COLORS } from '../../utils/format';
import { eqLabel, modelVersionLabel, reasonLabel } from '../../utils/labels';

export default function TsnCard({
  eq,
  summary,
  selected,
  onSelect,
  onExplain,
}: {
  eq: EquipmentState;
  summary?: { level: number; acknowledged: number; mlAcknowledged: boolean };
  selected: boolean;
  onSelect: () => void;
  onExplain?: () => void;
}) {
  const level = Math.min(4, Math.max(0, summary?.level ?? 0));
  const color = !summary ? '#94a3b8' : level > 0 ? LEVEL_COLORS[level] : summary.acknowledged ? '#3976bb' : LEVEL_COLORS[0];
  const calc = eq.thetaOSource === 'calculated';
  const pct = eq.remainingLifePct;
  const mlLevel = eq.ml?.level ?? null;
  const t = eq.telemetry ?? {};
  return (
    <Card
      className={selected ? 'tsn-card selected' : 'tsn-card'}
      data-testid={`tsn-card-${eq.code}`}
      hoverable
      onClick={onSelect}
      style={{ borderTop: `4px solid ${color}` }}
      title={
        <Space wrap>
          <button type="button" className="unit-select" aria-pressed={selected} onClick={onSelect}>
            {eqLabel(eq.code)}
          </button>
          {!summary ? <Tag>Статус уточняется</Tag> : level > 0 ? (
            <Tag color={LEVEL_TAG_COLORS[level]}>Активно · уровень {level}</Tag>
          ) : !summary.acknowledged && <Tag color="green">Нет активных</Tag>}
          {!!summary?.acknowledged && <Tag color="blue">Квитировано · {summary.acknowledged}</Tag>}
        </Space>
      }
      extra={
        <>
          {onExplain && (
            <Button
              size="small"
              icon={<CalculatorOutlined />}
              onClick={(e) => {
                e.stopPropagation();
                onExplain();
              }}
            >
              Полный расчёт
            </Button>
          )}
        </>
      }
    >
      <div className="unit-name">{eq.name}</div>
      <Row gutter={[12, 12]}>
        <Col xs={12} sm={8}>
          <Statistic
            title={
              <span>
                Масло θo{' '}
                {calc && (
                  <Tooltip title="Измеренное значение недостоверно или отсутствует — используется расчётное">
                    <Tag color="purple">расчётная</Tag>
                  </Tooltip>
                )}
              </span>
            }
            value={fmtNum(eq.thetaO, 1)}
            suffix="°C"
          />
        </Col>
        <Col xs={12} sm={8}>
          <Statistic
            title="Горячая точка θh"
            value={fmtNum(eq.thetaH, 1)}
            suffix="°C"
            valueStyle={{ color: (eq.thetaH ?? 0) >= 120 ? '#a8071a' : (eq.thetaH ?? 0) >= 110 ? '#f5222d' : undefined }}
          />
        </Col>
        <Col xs={12} sm={8}>
          <Statistic title="Скорость старения V" value={fmtNum(eq.V, 2)} valueStyle={{ color: (eq.V ?? 0) > 1 ? '#fa8c16' : undefined }} />
        </Col>
        <Col xs={12} sm={8}>
          <Statistic title="Износ L" value={fmtNum(eq.L, 0)} suffix="мин" />
        </Col>
        <Col xs={24} sm={16}>
          <div className="hint">Остаточный ресурс</div>
          <div style={{ fontSize: 20 }}>
            {fmtNum(eq.remainingLifeH, 0)} ч <Typography.Text type="secondary">({fmtNum(pct, 2)} %)</Typography.Text>
          </div>
          {pct != null && (
            <Progress
              percent={Math.max(0, Math.min(100, pct))}
              showInfo={false}
              size="small"
              strokeColor={pct < 10 ? '#f5222d' : pct < 25 ? '#fa8c16' : '#52c41a'}
            />
          )}
        </Col>
        <Col span={24}>
          <Space wrap size={[16, 4]}>
            <span>
              Расхождение ML{' '}
              <Tag color={summary?.mlAcknowledged ? 'blue' : mlLevel == null ? 'default' : LEVEL_TAG_COLORS[mlLevel]}>
                {mlLevel == null ? 'нет расчёта' : `уровень ${mlLevel}`}{summary?.mlAcknowledged && ' · квитировано'}
              </Tag>
              E = {fmtNum(eq.ml?.E, 2)} °C {eq.ml?.fit != null && <>(порог FIT {fmtNum(eq.ml.fit, 2)} °C)</>}{' '}
              <MlInfo fit={eq.ml?.fit} />
            </span>
            {t.I_HV && <span>I ВН: {fmtNum(t.I_HV.value, 0)} А</span>}
            {(t.AMBIENT || eq.ambient != null) && <span>Воздух: {fmtNum(t.AMBIENT?.value ?? eq.ambient, 1)} °C</span>}
            {t.FANS_ON && <span>Вентиляторы: {t.FANS_ON.value ? 'вкл' : 'выкл'}</span>}
            {t.TOP_OIL?.validity === 'invalid' && <Tag color="red">Температура масла недостоверна: {reasonLabel(t.TOP_OIL.reasonCode)}</Tag>}
          </Space>
        </Col>
        <Col span={24}>
          <Typography.Text type="secondary" style={{ fontSize: 12 }}>
            Расчёт на {fmtMsk(eq.ts)} (время модели){eq.ml?.modelVersion ? ` · ML-модель ${modelVersionLabel(eq.ml.modelVersion)}` : ''}
          </Typography.Text>
        </Col>
      </Row>
    </Card>
  );
}
