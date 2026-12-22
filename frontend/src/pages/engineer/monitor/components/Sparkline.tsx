import { useEffect, useRef, useState } from 'react';
import { formatSignalValue, Range } from '../format';
import { SignalKey } from '../registry';
import { axisTicks, sparkGeometry } from '../series';
import type { SeriesDto } from '../types';

export function useElementWidth<T extends HTMLElement>() {
  const ref = useRef<T>(null);
  const [width, setWidth] = useState(0);
  useEffect(() => {
    const el = ref.current;
    if (!el) return;
    setWidth(el.clientWidth);
    if (typeof ResizeObserver === 'undefined') return;
    const ro = new ResizeObserver(() => setWidth(el.clientWidth));
    ro.observe(el);
    return () => ro.disconnect();
  }, []);
  return [ref, width] as const;
}

const INK = '#215bcd';

/** Lightweight SVG miniature: line, step or bars; gaps break the path; hollow marker for a partial last bucket. */
export default function Sparkline({ k, series, range, height = 32, axes = false }: {
  k: SignalKey;
  series: SeriesDto | undefined;
  range: Range;
  height?: number;
  axes?: boolean;
}) {
  const [ref, measured] = useElementWidth<HTMLDivElement>();
  const left = axes ? 56 : 0;
  const bottom = axes ? 22 : 0;
  const w = Math.max(0, measured - left - (axes ? 8 : 4));
  const h = height - bottom;
  const g = w > 0 ? sparkGeometry(k, series, range, w, h) : null;
  return (
    <div ref={ref} style={{ width: '100%', height }}>
      {g && (
        <svg width={measured} height={height} role="presentation" aria-hidden="true" focusable="false" style={{ display: 'block', overflow: 'visible' }}>
          <g transform={`translate(${left},0)`}>
            {axes && <line x1={0} x2={w} y1={h} y2={h} stroke="#dae2ef" />}
            {g.bars.map((b, i) => <rect key={i} x={b.x} y={b.y} width={b.w} height={b.h} fill={INK} />)}
            {g.paths.map((d, i) => <path key={i} d={d} fill="none" stroke={INK} strokeWidth={1.6} strokeLinejoin="round" strokeLinecap="round" />)}
            {g.dots.map((d, i) => <circle key={i} cx={d.x} cy={d.y} r={2.2} fill={INK} />)}
            {g.last && (g.last.hollow
              ? <circle cx={g.last.x} cy={g.last.y} r={3} fill="#fff" stroke={INK} strokeWidth={1.5} />
              : <circle cx={g.last.x} cy={g.last.y} r={3} fill={INK} />)}
          </g>
          {axes && (
            <>
              <text className="axis" x={left - 6} y={8} textAnchor="end">{formatSignalValue(k, g.yMax)}</text>
              <text className="axis" x={left - 6} y={h} textAnchor="end">{formatSignalValue(k, g.yMin)}</text>
              {axisTicks(range).map((t, i) => (
                <text key={i} className="axis" x={left + (w * i) / 2} y={height - 4} textAnchor={i === 0 ? 'start' : i === 2 ? 'end' : 'middle'}>{t}</text>
              ))}
            </>
          )}
        </svg>
      )}
    </div>
  );
}
