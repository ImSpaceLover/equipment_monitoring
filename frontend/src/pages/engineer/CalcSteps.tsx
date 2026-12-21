// IEC 60076-7 calculation of one model minute, step by step: each formula, then the same formula with the
// actual numbers substituted, then the result. The browser recomputes every step from the inputs and marks a
// step whose recomputed value differs from the stored result, so the numbers shown are checked, not copied.
import { ReactNode } from 'react';
import { Alert, Tag, Tooltip, Typography } from 'antd';
import { fmtNum } from '../../utils/format';

type Rec = Record<string, unknown>;
const num = (v: unknown): number | null => (typeof v === 'number' && Number.isFinite(v) ? v : null);

/** Number with a fixed count of decimals, Russian decimal comma; negatives in parentheses inside formulas. */
function n(v: number | null, d = 2, wrapNegative = false): string {
  if (v === null) return '?';
  const s = fmtNum(v, d);
  return wrapNegative && v < 0 ? `(${s})` : s;
}

interface Step {
  title: string;
  clause?: string;
  formula: ReactNode;
  substituted: ReactNode;
  result: number | null;
  unit: string;
  digits?: number;
  /** value recomputed in the browser, compared with `result` */
  check?: number | null;
  note?: ReactNode;
}

const S = ({ children }: { children: ReactNode }) => <sub style={{ fontSize: '0.75em' }}>{children}</sub>;
const P = ({ children }: { children: ReactNode }) => <sup style={{ fontSize: '0.75em' }}>{children}</sup>;

function mismatch(a: number | null, b: number | null | undefined): boolean {
  if (a === null || b === null || b === undefined) return false;
  return Math.abs(a - b) > Math.max(1e-6, Math.abs(a) * 1e-4);
}

export function buildSteps(data: Rec): Step[] {
  const inp = (data.inputs ?? {}) as Rec;
  const c = (data.constants ?? {}) as Rec;
  const prev = (data.previousState ?? {}) as Rec;
  const mid = (data.intermediate ?? {}) as Rec;
  const res = (data.results ?? {}) as Rec;

  const I = num(inp.I_HV);
  const In = num(inp.RATED_CURRENT_HV);
  const K = num(inp.K) ?? (I !== null && In ? I / In : null);
  const ta = num(inp.theta_a);
  const R = num(c.R);
  const x = num(c.X);
  const y = num(c.Y);
  const dor = num(c.DELTA_THETA_OR);
  const hgr = num(c.H_GR);
  const k11 = num(c.K11);
  const k21 = num(c.K21);
  const k22 = num(c.K22);
  const to = num(c.TAU_O);
  const tw = num(c.TAU_W);
  const dt = num(c.DT_MIN) ?? 1;
  const ref = num(c.REFERENCE_LIFE_H);
  const toPrev = num(prev.theta_o);
  const d1Prev = num(prev.dth1);
  const d2Prev = num(prev.dth2);
  const lPrev = num(prev.L);

  const ok = (...v: (number | null)[]) => v.every((a) => a !== null);
  const kCalc = ok(I, In) ? I! / In! : null;
  const steady = ok(K, R, x, dor) ? Math.pow((1 + K! * K! * R!) / (1 + R!), x!) * dor! : null;
  const dO = ok(k11, to, steady, toPrev, ta) ? (dt / (k11! * to!)) * (steady! - (toPrev! - ta!)) : null;
  const ky = ok(K, y) ? Math.pow(K!, y!) : null;
  const dD1 = ok(k22, tw, k21, hgr, ky, d1Prev) ? (dt / (k22! * tw!)) * (k21! * hgr! * ky! - d1Prev!) : null;
  const dD2 = ok(k22, to, k21, hgr, ky, d2Prev) ? (dt / ((1 / k22!) * to!)) * ((k21! - 1) * hgr! * ky! - d2Prev!) : null;
  const oCalc = ok(toPrev, dO) ? toPrev! + dO! : null;
  const d1 = ok(d1Prev, dD1) ? d1Prev! + dD1! : null;
  const d2 = ok(d2Prev, dD2) ? d2Prev! + dD2! : null;
  const dh = ok(d1, d2) ? d1! - d2! : null;

  const usedCalc = res.thetaOSource === 'calculated' || inp.thetaOSource === 'calculated';
  const oUsed = num(res.thetaO) ?? (usedCalc ? oCalc : num(inp.TOP_OIL_measured));
  const thetaH = num(res.thetaH);
  const hCalc = ok(oUsed, num(mid.Delta_theta_h) ?? dh) ? oUsed! + (num(mid.Delta_theta_h) ?? dh!) : null;
  const vCalc = thetaH !== null ? Math.pow(2, (thetaH - 98) / 6) : null;
  const V = num(res.V);
  const lCalc = ok(lPrev, V) ? lPrev! + V! * dt : null;
  const L = num(res.L);
  const lifeCalc = ok(ref, L) ? ref! - L! / 60 : null;
  const life = num(res.remainingLifeH);
  const pctCalc = ok(ref, life) ? (100 * life!) / ref! : null;

  const thO = <>θ<S>o</S></>;
  const thA = <>θ<S>a</S></>;
  const thH = <>θ<S>h</S></>;
  const dTh1 = <>Δθ<S>h1</S></>;
  const dTh2 = <>Δθ<S>h2</S></>;
  const prevMark = <S>, пред.</S>;

  return [
    {
      title: 'Коэффициент нагрузки',
      clause: 'п. 8.2.3',
      formula: <>K = I<S>ВН</S> / I<S>ном</S></>,
      substituted: <>K = {n(I, 2)} А / {n(In, 1)} А</>,
      result: K,
      unit: '',
      digits: 4,
      check: kCalc,
    },
    {
      title: 'Установившееся превышение температуры масла над воздухом',
      clause: 'п. 8.2.3',
      formula: (
        <>
          Δθ<S>o,уст</S> = ((1 + K<P>2</P>·R) / (1 + R))<P>x</P> · Δθ<S>or</S>
        </>
      ),
      substituted: (
        <>
          Δθ<S>o,уст</S> = ((1 + {n(K, 4)}<P>2</P>·{n(R, 1)}) / (1 + {n(R, 1)}))<P>{n(x, 1)}</P> · {n(dor, 1)} К
        </>
      ),
      result: num(mid.steady_top_oil_rise) ?? steady,
      unit: 'К',
      check: steady,
    },
    {
      title: 'Приращение температуры масла за шаг',
      clause: 'п. 8.2.3',
      formula: (
        <>
          Dθ<S>o</S> = Δt / (k<S>11</S>·τ<S>o</S>) · (Δθ<S>o,уст</S> − ({thO}
          {prevMark} − {thA}))
        </>
      ),
      substituted: (
        <>
          Dθ<S>o</S> = {n(dt, 0)} / ({n(k11, 1)}·{n(to, 0)}) · ({n(steady, 2)} − ({n(toPrev, 2)} − {n(ta, 2)}))
        </>
      ),
      result: num(mid.D_theta_o) ?? dO,
      unit: 'К',
      digits: 4,
      check: dO,
    },
    {
      title: 'Расчётная температура верхних слоёв масла',
      formula: (
        <>
          {thO}
          <S>расч</S> = {thO}
          {prevMark} + Dθ<S>o</S>
        </>
      ),
      substituted: (
        <>
          {thO}
          <S>расч</S> = {n(toPrev, 2)} + {n(dO, 4, true)}
        </>
      ),
      result: num(mid.theta_o_calc) ?? oCalc,
      unit: '°C',
      check: oCalc,
    },
    {
      title: 'Первая составляющая превышения наиболее нагретой точки',
      clause: 'п. 8.2.3',
      formula: (
        <>
          {dTh1} = {dTh1}
          {prevMark} + Δt / (k<S>22</S>·τ<S>w</S>) · (k<S>21</S>·H·g<S>r</S>·K<P>y</P> − {dTh1}
          {prevMark})
        </>
      ),
      substituted: (
        <>
          {dTh1} = {n(d1Prev, 2)} + {n(dt, 0)} / ({n(k22, 1)}·{n(tw, 0)}) · ({n(k21, 1)}·{n(hgr, 1)}·{n(K, 4)}
          <P>{n(y, 1)}</P> − {n(d1Prev, 2)})
        </>
      ),
      result: num(mid.dth1) ?? d1,
      unit: 'К',
      check: d1,
    },
    {
      title: 'Вторая составляющая превышения наиболее нагретой точки',
      clause: 'п. 8.2.3',
      formula: (
        <>
          {dTh2} = {dTh2}
          {prevMark} + Δt / ((1/k<S>22</S>)·τ<S>o</S>) · ((k<S>21</S> − 1)·H·g<S>r</S>·K<P>y</P> − {dTh2}
          {prevMark})
        </>
      ),
      substituted: (
        <>
          {dTh2} = {n(d2Prev, 2)} + {n(dt, 0)} / ((1/{n(k22, 1)})·{n(to, 0)}) · (({n(k21, 1)} − 1)·{n(hgr, 1)}·
          {n(K, 4)}
          <P>{n(y, 1)}</P> − {n(d2Prev, 2)})
        </>
      ),
      result: num(mid.dth2) ?? d2,
      unit: 'К',
      check: d2,
    },
    {
      title: 'Превышение наиболее нагретой точки над маслом',
      formula: (
        <>
          Δθ<S>h</S> = {dTh1} − {dTh2}
        </>
      ),
      substituted: (
        <>
          Δθ<S>h</S> = {n(d1, 2)} − {n(d2, 2)}
        </>
      ),
      result: num(mid.Delta_theta_h) ?? dh,
      unit: 'К',
      check: dh,
    },
    {
      title: 'Температура наиболее нагретой точки обмотки',
      clause: 'п. 8.2.3',
      formula: (
        <>
          {thH} = {thO} + Δθ<S>h</S>
        </>
      ),
      substituted: (
        <>
          {thH} = {n(oUsed, 2)} + {n(num(mid.Delta_theta_h) ?? dh, 2)}
        </>
      ),
      note: usedCalc
        ? 'Измерение температуры масла недостоверно: взята расчётная температура масла.'
        : 'Взята измеренная температура масла (измерение достоверно).',
      result: thetaH,
      unit: '°C',
      check: hCalc,
    },
    {
      title: 'Относительная скорость старения изоляции',
      clause: 'п. 6.3',
      formula: (
        <>
          V = 2<P>({thH} − 98) / 6</P>
        </>
      ),
      substituted: (
        <>
          V = 2<P>({n(thetaH, 2)} − 98) / 6</P>
        </>
      ),
      result: V,
      unit: '',
      digits: 4,
      check: vCalc,
    },
    {
      title: 'Накопленный износ изоляции',
      clause: 'п. 6.3',
      formula: (
        <>
          L = L<S>пред.</S> + V·Δt
        </>
      ),
      substituted: (
        <>
          L = {n(lPrev, 2)} + {n(V, 4)}·{n(dt, 0)}
        </>
      ),
      result: L,
      unit: 'мин',
      check: lCalc,
    },
    {
      title: 'Остаточный ресурс изоляции',
      formula: (
        <>
          T<S>ост</S> = T<S>опорн</S> − L / 60
        </>
      ),
      substituted: (
        <>
          T<S>ост</S> = {n(ref, 0)} ч − {n(L, 2)} мин / 60
        </>
      ),
      result: life,
      unit: 'ч',
      digits: 1,
      check: lifeCalc,
    },
    {
      title: 'Остаточный ресурс, доля опорного срока',
      formula: (
        <>
          T<S>ост</S>, % = 100 · T<S>ост</S> / T<S>опорн</S>
        </>
      ),
      substituted: (
        <>
          T<S>ост</S>, % = 100 · {n(life, 1)} / {n(ref, 0)}
        </>
      ),
      result: num(res.remainingLifePct) ?? pctCalc,
      unit: '%',
      check: pctCalc,
    },
  ];
}

export default function CalcSteps({ data }: { data: Rec }) {
  const steps = buildSteps(data);
  const stable = ((data.intermediate ?? {}) as Rec).dt_lt_tau_w_half;
  const bad = steps.filter((s) => mismatch(s.result, s.check)).length;
  return (
    <div>
      {stable !== undefined && (
        <Alert
          style={{ marginBottom: 12 }}
          type={stable ? 'success' : 'error'}
          showIcon
          message={
            stable
              ? 'Условие устойчивости разностной схемы выполнено: Δt < τw / 2'
              : 'Условие устойчивости Δt < τw / 2 не выполнено — расчёт недостоверен'
          }
        />
      )}
      {bad > 0 && (
        <Alert
          style={{ marginBottom: 12 }}
          type="warning"
          showIcon
          message={`Проверка в браузере: ${bad} шаг(ов) не совпадают с сохранённым результатом`}
        />
      )}
      <ol className="calc-steps">
        {steps.map((s) => {
          const differs = mismatch(s.result, s.check);
          return (
            <li key={s.title}>
              <div className="calc-steps-title">
                <Typography.Text strong>{s.title}</Typography.Text>
                {s.clause && <Typography.Text type="secondary"> · МЭК 60076-7, {s.clause}</Typography.Text>}
              </div>
              <div className="calc-steps-math">{s.formula}</div>
              <div className="calc-steps-math">
                {s.substituted}{' '}
                <span className="calc-steps-result">
                  = {n(s.result, s.digits ?? 2)}
                  {s.unit ? ` ${s.unit}` : ''}
                </span>{' '}
                {differs && (
                  <Tooltip title={`Пересчёт в браузере даёт ${n(s.check ?? null, (s.digits ?? 2) + 2)}`}>
                    <Tag color="orange">не совпадает</Tag>
                  </Tooltip>
                )}
              </div>
              {s.note && (
                <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                  {s.note}
                </Typography.Text>
              )}
            </li>
          );
        })}
      </ol>
    </div>
  );
}
