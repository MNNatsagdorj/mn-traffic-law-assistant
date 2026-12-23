import { useCallback, useEffect, useState } from 'react';
import { isAbort } from '../api/chat';

/**
 * One read of a reference page (the rules, the fines): its data, whether it
 * failed, and a way to try again. {@code read} must be a stable function.
 */
export function useRead<T>(read: (signal: AbortSignal) => Promise<T>) {
  const [data, setData] = useState<T | null>(null);
  const [failed, setFailed] = useState(false);
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    const control = new AbortController();
    setFailed(false);
    read(control.signal).then(
      found => setData(found),
      e => { if (!isAbort(e)) setFailed(true); },
    );
    return () => control.abort();
  }, [read, attempt]);

  const retry = useCallback(() => setAttempt(n => n + 1), []);
  return { data, failed, retry };
}
