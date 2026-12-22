import { createContext, ReactNode, useCallback, useContext, useRef, useState } from 'react';

/** Polite aria-live region for selections, completed actions and warning changes (never telemetry ticks). */
const Ctx = createContext<(text: string) => void>(() => {});

export function AnnouncerProvider({ children }: { children: ReactNode }) {
  const [text, setText] = useState('');
  const flip = useRef(false);
  const announce = useCallback((t: string) => {
    // toggling a trailing no-break space makes repeated identical messages audible again
    flip.current = !flip.current;
    setText(t + (flip.current ? '\u00a0' : ''));
  }, []);
  return (
    <Ctx.Provider value={announce}>
      {children}
      <div className="sr-only" role="status" aria-live="polite" aria-atomic="true" data-testid="announcer">{text}</div>
    </Ctx.Provider>
  );
}

export const useAnnounce = () => useContext(Ctx);
