import { MlInfo } from '../../components/MlExplainer';
import { Button, Card, Col, Progress, Row, Space, Statistic, Tag, Tooltip, Typography } from 'antd';
import { CalculatorOutlined } from '@ant-design/icons';
import { EquipmentState } from '../../api/endpoints';
import { fmtNum, fmtUtc, LEVEL_COLORS, LEVEL_TAG_COLORS } from '../../utils/format';
import { eqLabel, modelVersionLabel, reasonLabel } from '../../utils/labels';

export default function TsnCard({
  eq,
  level,
  selected,
  onSelect,
  onExplain,
}: {
  eq: EquipmentState;
  level: number;
  selected: boolean;
  onSelect: () => void;
  onExplain?: () => void;
}) {
  const calc = eq.thetaOSource === 'calculated';
  const pct = eq.remainingLifePct;
  const mlLevel = eq.ml?.level ?? null;
  const t = eq.telemetry ?? {};
  return (
    <Card
      className="tsn-card"
      data-testid={`tsn-card-${eq.code}`}
      hoverable
      onClick={onSelect}
      style={{ borderTop: `4px solid ${LEVEL_COLORS[Math.min(4, Math.max(0, level))]}`, outline: selected ? '2px solid #1f5fa8' : undefined }}
      title={
        <Space>
          <span>{eqLabel(eq.code)}</span>
          <Typography.Text type="secondary" style={{ fontWeight: 'normal' }}>
            {eq.name}
          </Typography.Text>
        </Space>
      }
      extra={
        <Space>
          <Tag color={LEVEL_TAG_COLORS[Math.min(4, Math.max(0, level))]} style={{ fontWeight: 600 }}>
            {level > 0 ? `Предупреждение: уровень ${level}` : 'Норма'}
          </Tag>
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
        </Space>
      }
    >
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
            title="Наиб. нагретая точка θh"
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
          <div style={{ color: 'rgba(0,0,0,.45)', fontSize: 14 }}>Остаточный ресурс</div>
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
              ML-расхождение:{' '}
              <Tag color={LEVEL_TAG_COLORS[Math.min(4, Math.max(0, mlLevel ?? 0))]}>уровень {mlLevel ?? '—'}</Tag>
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
            Расчёт на {fmtUtc(eq.ts)} (время модели){eq.ml?.modelVersion ? ` · ML-модель ${modelVersionLabel(eq.ml.modelVersion)}` : ''}
          </Typography.Text>
        </Col>
      </Row>
    </Card>
  );
}
