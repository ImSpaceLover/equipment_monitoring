import { MouseEvent, useEffect, useRef, useState } from 'react';
import { formatSignalValue, Range, toMs } from '../format';
import { SignalKey } from '../registry';
import { axisTicks, sparkGeometry, valueDomain } from '../series';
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
const PLUM = '#855791';

/**
 * Lightweight SVG miniature: line, step or bars; gaps break the path; hollow marker for a partial last bucket.
 * With a comparison, period B is drawn dashed at the same elapsed offset on one shared Y scale. `cursor` draws the
 * linked hover or pinned instant; `unavailable` shades requested portions outside the archive.
 */
export default function Sparkline({ k, series, range, height = 32, axes = false, compare, cursor, onCursor, unavailable }: {
  k: SignalKey;
  series: SeriesDto | undefined;
  range: Range;
  height?: number;
  axes?: boolean;
  compare?: { series: SeriesDto | undefined; range: Range } | null;
  cursor?: number | null;
  onCursor?: (t: number | null) => void;
  unavailable?: Range[];
}) {
  const [ref, measured] = useElementWidth<HTMLDivElement>();
  const left = axes ? 56 : 0;
  const bottom = axes ? 22 : 0;
  const w = Math.max(0, measured - left - (axes ? 8 : 4));
  const h = height - bottom;
  const a = toMs(range.from)!;
  const z = toMs(range.to)!;
  const domain = compare ? valueDomain(k, [series, compare.series]) : undefined;
  const g = w > 0 ? sparkGeometry(k, series, range, w, h, { domain }) : null;
  const gb = w > 0 && compare ? sparkGeometry(k, compare.series, range, w, h, { domain, shift: a - toMs(compare.range.from)! }) : null;
  const x = (t: number) => ((t - a) / Math.max(1, z - a)) * w;
  const move = (e: MouseEvent<HTMLDivElement>) => {
    if (!onCursor || w <= 0) return;
    const px = e.clientX - e.currentTarget.getBoundingClientRect().left - left;
    if (px < 0 || px > w) { onCursor(null); return; }
    onCursor(Math.floor((a + (px / w) * (z - a)) / 60_000) * 60_000);
  };
  return (
    <div ref={ref} style={{ width: '100%', height }} onMouseMove={onCursor ? move : undefined} onMouseLeave={onCursor ? () => onCursor(null) : undefined}>
      {g && (
        <svg width={measured} height={height} role="presentation" aria-hidden="true" focusable="false" style={{ display: 'block', overflow: 'visible' }}>
          <g transform={`translate(${left},0)`}>
            {(unavailable ?? []).map((u, i) => {
              const x0 = Math.max(0, x(toMs(u.from)!));
              const x1 = Math.min(w, x(toMs(u.to)!));
              return x1 > x0 ? <rect key={i} className="unavail" x={x0} y={0} width={x1 - x0} height={h} fill="#eef1f6" /> : null;
            })}
            {axes && <line x1={0} x2={w} y1={h} y2={h} stroke="#dae2ef" />}
            {gb?.bars.map((b, i) => <rect key={`b${i}`} x={b.x + b.w * 0.5} y={b.y} width={b.w * 0.5} height={b.h} fill={PLUM} />)}
            {gb?.paths.map((d, i) => <path key={`b${i}`} d={d} fill="none" stroke={PLUM} strokeWidth={1.4} strokeDasharray="4 3" />)}
            {gb?.dots.map((d, i) => <rect key={`b${i}`} x={d.x - 2} y={d.y - 2} width={4} height={4} fill={PLUM} />)}
            {g.bars.map((b, i) => <rect key={i} x={b.x} y={b.y} width={gb ? b.w * 0.5 : b.w} height={b.h} fill={INK} />)}
            {g.paths.map((d, i) => <path key={i} d={d} fill="none" stroke={INK} strokeWidth={1.6} strokeLinejoin="round" strokeLinecap="round" />)}
            {g.dots.map((d, i) => <circle key={i} cx={d.x} cy={d.y} r={2.2} fill={INK} />)}
            {g.last && cursor == null && (g.last.hollow
              ? <circle cx={g.last.x} cy={g.last.y} r={3} fill="#fff" stroke={INK} strokeWidth={1.5} />
              : <circle cx={g.last.x} cy={g.last.y} r={3} fill={INK} />)}
            {cursor != null && cursor >= a && cursor < z && <line className="cursor" x1={x(cursor)} x2={x(cursor)} y1={0} y2={h} stroke="#162a48" strokeDasharray="2 2" />}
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
