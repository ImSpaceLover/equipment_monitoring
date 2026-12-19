import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Button, Card, Col, DatePicker, Empty, Row, Segmented, Space, Spin, Tabs, Typography } from 'antd';
import type { Dayjs } from 'dayjs';
import { diagApi, EquipmentState, MlPoint, SeriesPoint, ThermalHistory, Warning } from '../../api/endpoints';
import { useTopic } from '../../hooks/useTopic';
import { usePolling } from '../../hooks/usePolling';
import TimeChart, { ChartSeries } from '../../components/TimeChart';
import { pickerTime, fromPicker, fmtMsk } from '../../utils/format';
import { MlExplainerPanel } from '../../components/MlExplainer';
import TsnCard from './TsnCard';
import WarningsFeed from './WarningsFeed';
import { eqLabel } from '../../utils/labels';
import ExplainModal from './ExplainModal';

type LiveMsg = Record<string, unknown> & { type?: string };

const DAY_MS = 24 * 3600_000;

/** One subscription per equipment (hooks need a fixed count, so one component each). */
function TelemetrySubscriber({ code, onMsg }: { code: string; onMsg: (code: string, m: LiveMsg) => void }) {
  useTopic<LiveMsg>(`/topic/telemetry/${code}`, (m) => onMsg(code, m));
  return null;
}

function num(v: unknown): number | null {
  if (v === null || v === undefined || v === '') return null;
  if (typeof v === 'boolean') return v ? 1 : 0;
  const n = Number(v);
  return Number.isFinite(n) ? n : null;
}

function appendPoint(h: ThermalHistory, key: string, t: number, v: number | null, windowMs?: number): ThermalHistory {
  const arr = h.series[key] ? [...h.series[key]] : [];
  const last = arr[arr.length - 1];
  if (last && last[0] === t) arr[arr.length - 1] = [t, v];
  else if (!last || last[0] < t) arr.push([t, v]);
  else return h; // out of order: ignore
  let trimmed = arr;
  if (windowMs) {
    const cut = t - windowMs;
    let i = 0;
    while (i < arr.length && arr[i][0] < cut) i++;
    trimmed = i > 0 ? arr.slice(i) : arr;
  }
  return { ...h, series: { ...h.series, [key]: trimmed } };
}

export function temperatureSeries(h: ThermalHistory | null): ChartSeries[] {
  const s = h?.series ?? {};
  const pick = (key: string, color: string, dashed = false): ChartSeries | null =>
    s[key] ? { key, data: s[key], color, dashed } : null;
  return [
    pick('THETA_H', '#d4380d'),
    pick('TOP_OIL', '#1f5fa8'),
    pick('THETA_O_CALC', '#722ed1', true),
    pick('AMBIENT', '#52c41a'),
  ].filter(Boolean) as ChartSeries[];
}

export function loadSeries(h: ThermalHistory | null): ChartSeries[] {
  const s = h?.series ?? {};
  const out: ChartSeries[] = [];
  if (s.I_HV) out.push({ key: 'I_HV', name: 'Ток ВН, А', data: s.I_HV, color: '#13c2c2' });
  if (s.V) out.push({ key: 'V', name: 'Скорость старения V', data: s.V, yAxis: 1, color: '#fa8c16' });
  return out;
}

export const TEMP_MARKS = [
  { y: 110, label: '110 °C', color: '#fa8c16' },
  { y: 120, label: '120 °C предел', color: '#f5222d' },
];

export function mlSeries(points: MlPoint[]): ChartSeries[] {
  const t = (p: MlPoint) => Date.parse(p.ts);
  const valid = points.filter((p) => !Number.isNaN(t(p)));
  return [
    { key: 'measured', name: 'Измерено θo (среднее за час)', data: valid.map((p) => [t(p), num(p.measured)] as SeriesPoint), color: '#1f5fa8' },
    { key: 'predicted', name: 'Прогноз θo (ML)', data: valid.map((p) => [t(p), num(p.predicted)] as SeriesPoint), color: '#722ed1', dashed: true },
    { key: 'E', name: 'Расхождение E = измерено − прогноз', data: valid.map((p) => [t(p), num(p.E)] as SeriesPoint), yAxis: 1, color: '#fa541c' },
    { key: 'level', name: 'Уровень расхождения 0–4', data: valid.map((p) => [t(p), num(p.level)] as SeriesPoint), yAxis: 1, color: '#a8071a', step: true },
  ];
}

export default function EngineerPage() {
  const [equipment, setEquipment] = useState<EquipmentState[]>([]);
  const [eqLoading, setEqLoading] = useState(true);
  const [selected, setSelected] = useState<string | null>(null);
  const [history, setHistory] = useState<ThermalHistory | null>(null);
  const [histLoading, setHistLoading] = useState(false);
  const [ml, setMl] = useState<MlPoint[]>([]);
  const [warnStatus, setWarnStatus] = useState<'open' | 'all'>('open');
  const warnings = usePolling(() => diagApi.warnings(warnStatus), 60_000, [warnStatus]);
  const [explain, setExplain] = useState<{ code: string; ts?: string | null } | null>(null);
  const [range, setRange] = useState<[Dayjs, Dayjs] | null>(null);
  const [period, setPeriod] = useState<ThermalHistory | null>(null);
  const [periodLoading, setPeriodLoading] = useState(false);
  const [chartTab, setChartTab] = useState<string>('temp');
  const selectedRef = useRef<string | null>(null);
  selectedRef.current = selected;

  // initial load + slow resync of cards
  useEffect(() => {
    let alive = true;
    const load = async () => {
      try {
        const list = await diagApi.equipment();
        if (!alive) return;
        setEquipment((prev) =>
          list.map((e) => {
            const p = prev.find((x) => x.code === e.code);
            // keep newer live values if REST is older
            if (p?.ts && e.ts && Date.parse(p.ts) > Date.parse(e.ts)) return { ...e, ...p, name: e.name ?? p.name };
            return { ...p, ...e, telemetry: p?.telemetry };
          }),
        );
        setSelected((s) => s ?? list[0]?.code ?? null);
      } catch {
        /* shown below as empty */
      } finally {
        if (alive) setEqLoading(false);
      }
    };
    void load();
    const t = setInterval(load, 60_000);
    return () => {
      alive = false;
      clearInterval(t);
    };
  }, []);

  // history of the selected TSN
  useEffect(() => {
    if (!selected) return;
    setHistLoading(true);
    setHistory(null);
    diagApi
      .thermalHistory(selected, { hours: 24 })
      .then(setHistory)
      .catch(() => setHistory({ series: {} }))
      .finally(() => setHistLoading(false));
    diagApi
      .mlHistory(selected, 48)
      .then(setMl)
      .catch(() => setMl([]));
    setPeriod(null);
  }, [selected]);

  const onLive = useCallback((code: string, m: LiveMsg) => {
    if (!m || typeof m !== 'object') return;
    const type = m.type ?? ('thetaH' in m ? 'thermal' : 'E' in m ? 'ml' : 'telemetry');
    const ts = typeof m.ts === 'string' ? m.ts : undefined;
    const t = ts ? Date.parse(ts) : NaN;
    setEquipment((list) =>
      list.map((e) => {
        if (e.code !== code) return e;
        if (type === 'thermal') {
          if (e.ts && ts && Date.parse(e.ts) > t) return e;
          return {
            ...e,
            ts: ts ?? e.ts,
            thetaO: num(m.thetaO),
            thetaOSource: (m.thetaOSource as string) ?? e.thetaOSource,
            thetaH: num(m.thetaH),
            V: num(m.V),
            L: num(m.L),
            remainingLifeH: num(m.remainingLifeH),
            remainingLifePct: num(m.remainingLifePct) ?? e.remainingLifePct,
            ambient: num(m.thetaA) ?? e.ambient,
            k: num(m.k),
          };
        }
        if (type === 'ml') {
          return {
            ...e,
            ml: {
              E: num(m.E),
              fit: num(m.fit),
              level: num(m.level),
              modelVersion: (m.modelVersion as string) ?? e.ml?.modelVersion,
              ts: ts ?? null,
              predicted: num(m.predicted),
              measured: num(m.measured),
            },
          };
        }
        const pc = m.parameterCode as string | undefined;
        if (!pc) return e;
        return {
          ...e,
          telemetry: {
            ...(e.telemetry ?? {}),
            [pc]: { value: num(m.value), validity: m.validity as string, ts, reasonCode: m.reasonCode as string | null },
          },
        };
      }),
    );
    if (code !== selectedRef.current || Number.isNaN(t)) return;
    if (type === 'thermal') {
      setHistory((h) => {
        if (!h) return h;
        let n = appendPoint(h, 'THETA_H', t, num(m.thetaH), DAY_MS);
        if (m.thetaOCalc !== undefined) n = appendPoint(n, 'THETA_O_CALC', t, num(m.thetaOCalc), DAY_MS);
        if (m.V !== undefined) n = appendPoint(n, 'V', t, num(m.V), DAY_MS);
        return n;
      });
    } else if (type === 'ml') {
      setMl((list) => {
        const p: MlPoint = { ts: ts!, predicted: num(m.predicted), measured: num(m.measured), E: num(m.E), fit: num(m.fit), level: num(m.level) };
        const rest = list.filter((x) => x.ts !== ts);
        return [...rest, p].slice(-500);
      });
    } else {
      const pc = m.parameterCode as string | undefined;
      if (pc && ['TOP_OIL', 'AMBIENT', 'I_HV'].includes(pc))
        setHistory((h) => (h ? appendPoint(h, pc, t, num(m.value), DAY_MS) : h));
    }
  }, []);

  useTopic<Warning>('/topic/warnings', (w) => {
    if (!w || typeof w !== 'object') return;
    const id = w.id ?? w.alertId;
    if (id == null) return;
    warnings.setData((list) => {
      const arr = list ?? [];
      const i = arr.findIndex((x) => x.id === id);
      const merged = { ...(i >= 0 ? arr[i] : {}), ...w, id } as Warning;
      if (warnStatus === 'open' && merged.status === 'reset') return arr.filter((x) => x.id !== id);
      if (i >= 0) return arr.map((x, j) => (j === i ? merged : x));
      return [merged, ...arr];
    });
  });

  const levelByCode = useMemo(() => {
    const m: Record<string, number> = {};
    for (const w of warnings.data ?? [])
      if (w.status !== 'reset' && w.equipmentId) m[w.equipmentId] = Math.max(m[w.equipmentId] ?? 0, w.level ?? 0);
    return m;
  }, [warnings.data]);

  const loadPeriod = async () => {
    if (!selected || !range) return;
    setPeriodLoading(true);
    try {
      setPeriod(await diagApi.thermalHistory(selected, { from: fromPicker(range[0]).toISOString(), to: fromPicker(range[1]).toISOString() }));
    } finally {
      setPeriodLoading(false);
    }
  };

  // default period = 7 days up to the latest data timestamp (model time)
  useEffect(() => {
    if (range) return;
    const eq = equipment.find((e) => e.code === selected);
    const end = history?.to ? pickerTime(history.to) : eq?.ts ? pickerTime(eq.ts) : null;
    if (end?.isValid()) setRange([end.subtract(7, 'day'), end]);
  }, [history, equipment, selected, range]);

  const sel = equipment.find((e) => e.code === selected);
  const tempSeries = useMemo(() => temperatureSeries(history), [history]);
  const ldSeries = useMemo(() => loadSeries(history), [history]);
  const mlS = useMemo(() => mlSeries(ml), [ml]);
  const periodTemp = useMemo(() => temperatureSeries(period), [period]);

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }}>
      {equipment.map((e) => (
        <TelemetrySubscriber key={e.code} code={e.code} onMsg={onLive} />
      ))}
      <Spin spinning={eqLoading}>
        <Row gutter={[16, 16]}>
          {equipment.length === 0 && !eqLoading && (
            <Col span={24}>
              <Card>
                <Empty description="Нет данных о состоянии ТСН" />
              </Card>
            </Col>
          )}
          {equipment.map((e) => (
            <Col xs={24} lg={12} key={e.code}>
              <TsnCard
                eq={e}
                level={Math.max(levelByCode[e.code] ?? 0, e.warningLevel ?? 0)}
                selected={e.code === selected}
                onSelect={() => setSelected(e.code)}
                onExplain={() => setExplain({ code: e.code, ts: e.ts })}
              />
            </Col>
          ))}
        </Row>
      </Spin>

      <Card
        title={
          <Space wrap>
            Графики
            {equipment.length > 1 && (
              <Segmented
                options={equipment.map((e) => ({ label: eqLabel(e.code), value: e.code }))}
                value={selected ?? undefined}
                onChange={(v) => setSelected(String(v))}
              />
            )}
          </Space>
        }
        extra={
          <Typography.Text type="secondary">
            последние 24 ч данных{history?.to ? ` до ${fmtMsk(history.to)}` : sel?.ts ? ` до ${fmtMsk(sel.ts)}` : ''} · время модели
          </Typography.Text>
        }
      >
        <Tabs
          activeKey={chartTab}
          onChange={setChartTab}
          items={[
            {
              key: 'temp',
              label: 'Температуры (24 ч)',
              children: tempSeries.length || histLoading ? (
                <TimeChart series={tempSeries} loading={histLoading} markLines={TEMP_MARKS} />
              ) : (
                <Empty description="Нет данных за последние 24 ч" />
              ),
            },
            {
              key: 'load',
              label: 'Нагрузка и старение (24 ч)',
              children: ldSeries.length ? (
                <TimeChart series={ldSeries} yNames={['А', 'V']} loading={histLoading} />
              ) : (
                <Empty description="Нет данных" />
              ),
            },
            {
              key: 'ml',
              label: 'ML-модель (48 ч)',
              children: (
                <>
                  <MlExplainerPanel fit={ml[ml.length - 1]?.fit} />
                  {ml.length ? (
                    <TimeChart series={mlS} yNames={['°C', 'E, °C; уровень']} />
                  ) : (
                    <Empty description="Нет результатов ML-модели" />
                  )}
                </>
              ),
            },
            {
              key: 'period',
              label: 'За период',
              children: (
                <>
                  <Space style={{ marginBottom: 12 }} wrap>
                    <DatePicker.RangePicker
                      showTime
                      format="DD.MM.YYYY HH:mm [МСК]"
                      value={range}
                      onChange={(v) => setRange(v && v[0] && v[1] ? [v[0], v[1]] : null)}
                    />
                    <Button type="primary" onClick={loadPeriod} loading={periodLoading} disabled={!range}>
                      Показать
                    </Button>
                  </Space>
                  {period ? (
                    periodTemp.length ? (
                      <TimeChart series={periodTemp} markLines={TEMP_MARKS} loading={periodLoading} />
                    ) : (
                      <Empty description="Нет данных за период" />
                    )
                  ) : (
                    <Empty description="Выберите период и нажмите «Показать»" />
                  )}
                </>
              ),
            },
          ]}
        />
      </Card>

      <WarningsFeed
        warnings={warnings.data ?? []}
        loading={warnings.loading && !warnings.data}
        status={warnStatus}
        onStatus={setWarnStatus}
        onChanged={(w, id) => {
          if (w) warnings.setData((l) => (l ?? []).map((x) => (x.id === id ? { ...x, ...w } : x)));
          else void warnings.reload();
        }}
      />

      <ExplainModal code={explain?.code ?? null} ts={explain?.ts} onClose={() => setExplain(null)} />
    </Space>
  );
}
