import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { laws as readLaws, type Law } from '../api/chat';

interface Laws {
  /** By id; empty until read, and when the backend could not be reached. */
  byId: Map<string, Law>;
  /** The last read came back empty: the backend is down, or has no laws. */
  failed: boolean;
  /** Reads the list again if it is still empty: an answer that arrived proves the backend is up. */
  ensure: () => void;
}

const EMPTY = new Map<string, Law>();
const LawsContext = createContext<Laws>({ byId: EMPTY, failed: false, ensure: () => undefined });

/** The laws the assistant answers from: their names, their pages on legalinfo.mn, the day of the text. */
export function LawsProvider({ children }: { children: ReactNode }) {
  const [byId, setById] = useState(EMPTY);
  const [failed, setFailed] = useState(false);
  const reading = useRef(false);
  const have = useRef(false);

  const ensure = useCallback(() => {
    if (have.current || reading.current) return;
    reading.current = true;
    setFailed(false);
    void readLaws().then(found => {
      reading.current = false;
      if (found.size) {
        have.current = true;
        setById(found);
      } else {
        setFailed(true);
      }
    });
  }, []);

  useEffect(ensure, [ensure]);

  const value = useMemo(() => ({ byId, failed, ensure }), [byId, failed, ensure]);
  return <LawsContext.Provider value={value}>{children}</LawsContext.Provider>;
}

export function useLaws(): Laws {
  return useContext(LawsContext);
}
