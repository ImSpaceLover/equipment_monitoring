import { useEffect, useRef, useState } from 'react';
import { getStompStatus, onStompStatus, StompStatus, subscribe } from '../api/stomp';

/** Subscribe to a STOMP topic for the lifetime of the component. Handler may change freely. */
export function useTopic<T = unknown>(topic: string | null | undefined, handler: (body: T) => void) {
  const ref = useRef(handler);
  ref.current = handler;
  useEffect(() => {
    if (!topic) return;
    return subscribe(topic, (b) => ref.current(b as T));
  }, [topic]);
}

export function useStompStatus(): StompStatus {
  const [s, setS] = useState<StompStatus>(getStompStatus());
  useEffect(() => onStompStatus(setS), []);
  return s;
}
