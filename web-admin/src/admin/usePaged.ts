import { useCallback, useEffect, useRef, useState } from 'react';
import { messageOf } from '../api/client';

export const PAGE = 50;

/**
 * A list paged back by id: the first page, then "Цааш" for older rows. A
 * reply that arrives after a newer request (a filter changed) is dropped.
 */
export function usePaged<T extends { id: number }>(fetchPage: (before: number | undefined) => Promise<T[]>) {
  const [rows, setRows] = useState<T[]>([]);
  const [more, setMore] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);
  const seq = useRef(0);
  const rowsRef = useRef(rows);
  rowsRef.current = rows;

  const load = useCallback(async (next: boolean) => {
    const n = ++seq.current;
    const current = rowsRef.current;
    setLoading(true);
    try {
      const got = await fetchPage(next && current.length ? current[current.length - 1].id : undefined);
      if (n !== seq.current) return;
      setRows(next ? current.concat(got) : got);
      setMore(got.length === PAGE);
      setError(null);
    } catch (e) {
      if (n !== seq.current) return;
      setError(messageOf(e));
      if (!next) { setRows([]); setMore(false); }
    } finally {
      if (n === seq.current) setLoading(false);
    }
  }, [fetchPage]);

  useEffect(() => { void load(false); }, [load]);

  return { rows, setRows, more, error, loading, reload: () => load(false), loadMore: () => load(true) };
}
