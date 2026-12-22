import { KeyboardEvent, MouseEvent, SyntheticEvent, useCallback, useEffect, useId, useLayoutEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { useLayer } from './layers';

/**
 * Small circled «!» beside a parameter name (SEL-02). Hover, focus or tap reveals a short source line and a
 * detail line. Focus and tap hold it open; Escape, a second tap or an outside click close it. The button never
 * sorts, selects, drags or acknowledges: every pointer and key event stops here.
 */
export default function SourceHint({ name, lines, label }: {
  /** parameter name: the button is named «Источник параметра {name}» */
  name: string;
  lines: (string | null | undefined)[];
  /** override the accessible name entirely */
  label?: string;
}) {
  const id = useId();
  const btn = useRef<HTMLButtonElement>(null);
  const tip = useRef<HTMLDivElement>(null);
  const [hover, setHover] = useState(false);
  const [held, setHeld] = useState(false);
  const [pos, setPos] = useState<{ left: number; top: number; above: boolean } | null>(null);
  const hideTimer = useRef<ReturnType<typeof setTimeout>>();
  const pointerFocus = useRef(false);
  const open = hover || held;
  const text = lines.filter(Boolean) as string[];
  useLayer(open);

  const place = useCallback(() => {
    const b = btn.current?.getBoundingClientRect();
    if (!b) return;
    const w = Math.min(320, window.innerWidth - 16);
    const left = Math.max(8, Math.min(b.left + b.width / 2 - w / 2, window.innerWidth - w - 8));
    const above = b.bottom + 90 > window.innerHeight && b.top > 100;
    setPos({ left, top: above ? b.top - 6 : b.bottom + 6, above });
  }, []);

  useLayoutEffect(() => {
    if (open) place();
  }, [open, place]);

  useEffect(() => {
    if (!open) return;
    const outside = (e: PointerEvent) => {
      const t = e.target as Node;
      if (btn.current?.contains(t) || tip.current?.contains(t)) return;
      setHeld(false);
      setHover(false);
    };
    const reposition = () => place();
    document.addEventListener('pointerdown', outside, true);
    window.addEventListener('scroll', reposition, true);
    window.addEventListener('resize', reposition);
    return () => {
      document.removeEventListener('pointerdown', outside, true);
      window.removeEventListener('scroll', reposition, true);
      window.removeEventListener('resize', reposition);
    };
  }, [open, place]);

  useEffect(() => () => clearTimeout(hideTimer.current), []);

  const stop = (e: SyntheticEvent) => e.stopPropagation();
  const enter = () => {
    clearTimeout(hideTimer.current);
    setHover(true);
  };
  const leave = () => {
    clearTimeout(hideTimer.current);
    hideTimer.current = setTimeout(() => setHover(false), 150);
  };
  const onClick = (e: MouseEvent) => {
    e.stopPropagation();
    e.preventDefault();
    setHeld((h) => !h);
    setHover(false);
  };
  const onKeyDown = (e: KeyboardEvent) => {
    if (e.key === 'Escape') {
      if (open) {
        // innermost layer first: the drawer or dialog around this button stays open
        e.stopPropagation();
        e.preventDefault();
        setHeld(false);
        setHover(false);
      }
      return;
    }
    if (e.key === 'Enter' || e.key === ' ') e.stopPropagation();
  };

  return (
    <>
      <button
        ref={btn}
        type="button"
        className={'src-hint' + (open ? ' open' : '')}
        aria-label={label ?? `Источник параметра ${name}`}
        aria-describedby={id}
        aria-expanded={open}
        draggable={false}
        onClick={onClick}
        onMouseDown={stop}
        onPointerDown={(e) => { pointerFocus.current = true; e.stopPropagation(); }}
        onDoubleClick={stop}
        onKeyDown={onKeyDown}
        onKeyUp={stop}
        onMouseEnter={enter}
        onMouseLeave={leave}
        onFocus={() => {
          // keyboard focus holds the hint open; a tap toggles it in onClick instead
          if (!pointerFocus.current) setHeld(true);
          pointerFocus.current = false;
        }}
        onBlur={(e) => { if (!tip.current?.contains(e.relatedTarget as Node)) setHeld(false); }}
        onDragStart={(e) => { e.preventDefault(); e.stopPropagation(); }}
      >
        <svg viewBox="0 0 16 16" width="14" height="14" aria-hidden="true" focusable="false">
          <circle cx="8" cy="8" r="6.6" fill="none" stroke="currentColor" strokeWidth="1.3" />
          <path d="M8 4.3v4.6" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" />
          <circle cx="8" cy="11.4" r="0.95" fill="currentColor" />
        </svg>
      </button>
      <span id={id} className="sr-only">{text.join('. ')}</span>
      {open && pos && createPortal(
        <div
          ref={tip}
          className={'src-hint-tip' + (pos.above ? ' above' : '')}
          role="tooltip"
          style={{ left: pos.left, top: pos.top }}
          onMouseEnter={enter}
          onMouseLeave={leave}
          onPointerDown={stop}
          onClick={stop}
        >
          {text.map((t, i) => <div key={i} className={i === 0 ? 'src-hint-first' : 'src-hint-detail'}>{t}</div>)}
        </div>,
        document.body,
      )}
    </>
  );
}
