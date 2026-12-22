// The review desk's state, above the desk and the history list, so a trip to
// the list keeps the queue, the skipped rows and the decision undo reverts.
//
// Desk state is a mutable record plus a re-render counter, not React state:
// a decision is async, and a second keypress in the same tick must see that
// the first one is in flight (busy) before React re-renders.
import { createContext, useCallback, useContext, useMemo, useReducer, useRef, useState, type ReactNode } from 'react';
import * as api from '../api/client';
import { useAuth } from '../auth/AuthProvider';

export const BATCH = 80;

export interface Desk {
  rows: api.QueueRow[];
  i: number;
  /** the one decision undo reverts */
  last: { row: api.QueueRow; action: api.Action } | null;
  /** a decision or undo is in flight: further input is ignored */
  busy: boolean;
  loading: boolean;
  /** the queue must be fetched before it is shown (first visit, filter changed) */
  stale: boolean;
  /** why the last action failed; the desk stays on the row */
  status: string | null;
  /** why the queue could not be loaded */
  error: string | null;
  skipped: Set<string>;
  loadSeq: number;
}

interface Review {
  desk: Desk;
  row: api.QueueRow | undefined;
  legal: boolean;
  kind: api.Kind | '';
  setKind(kind: api.Kind | ''): void;
  progress: api.Progress[] | null;
  load(): Promise<void>;
  decide(action: api.Action, reason?: string | null): Promise<void>;
  /** approve (legal stage) or qa_pass (QA stage) */
  pass(): Promise<void>;
  skip(): void;
  undo(): Promise<void>;
}

const ReviewContext = createContext<Review | null>(null);

export function useReview(): Review {
  const r = useContext(ReviewContext);
  if (!r) throw new Error('useReview outside ReviewProvider');
  return r;
}

const key = (r: api.QueueRow) => r.kind + ':' + r.rowId;

export function ReviewProvider({ children }: { children: ReactNode }) {
  const { me } = useAuth();
  const legal = me?.stage === 'legal';
  const [version, rerender] = useReducer((n: number) => n + 1, 0);
  const desk = useRef<Desk>({
    rows: [], i: 0, last: null, busy: false, loading: false, stale: true,
    status: null, error: null, skipped: new Set(), loadSeq: 0,
  }).current;
  const [kind, setKindState] = useState<api.Kind | ''>('');
  const kindRef = useRef(kind);
  const [progress, setProgress] = useState<api.Progress[] | null>(null);

  const refreshProgress = useCallback(() => {
    api.progress().then(setProgress, () => { /* the counts are a convenience */ });
  }, []);

  const load = useCallback(async () => {
    const seq = ++desk.loadSeq;
    desk.stale = false;
    desk.loading = true;
    rerender();
    try {
      const got = await api.queue(kindRef.current, BATCH);
      if (seq !== desk.loadSeq) return;
      desk.rows = got.filter(r => !desk.skipped.has(key(r)));
      desk.i = 0;
      desk.status = null;
      desk.error = null;
    } catch (e) {
      if (seq !== desk.loadSeq) return;
      desk.rows = [];
      desk.i = 0;
      desk.error = api.messageOf(e);
    } finally {
      if (seq === desk.loadSeq) {
        desk.loading = false;
        rerender();
      }
    }
    refreshProgress();
  }, [desk, refreshProgress]);

  // Next row; past the end of the batch, decided rows have left the queue,
  // so fetch the next batch.
  const advance = useCallback(() => {
    desk.i++;
    if (desk.i >= desk.rows.length && desk.rows.length) void load();
  }, [desk, load]);

  const decide = useCallback(async (action: api.Action, reason: string | null = null) => {
    const row = desk.rows[desk.i];
    if (!row || desk.busy || desk.loading) return;
    desk.busy = true;
    rerender();
    try {
      await api.decide({ kind: row.kind ?? '', rowId: row.rowId, action, reason });
      desk.last = { row, action };
      desk.status = null;
      advance();
      refreshProgress();
    } catch (e) {
      desk.status = api.messageOf(e); // stay on the row: nothing was saved
    } finally {
      desk.busy = false;
      rerender();
    }
  }, [desk, advance, refreshProgress]);

  const pass = useCallback(() => decide(legal ? 'approve' : 'qa_pass'), [decide, legal]);

  const skip = useCallback(() => {
    const row = desk.rows[desk.i];
    if (!row || desk.busy || desk.loading) return;
    desk.skipped.add(key(row));
    advance();
    rerender();
  }, [desk, advance]);

  const undo = useCallback(async () => {
    const last = desk.last;
    if (!last || desk.busy || desk.loading) return;
    desk.busy = true;
    rerender();
    try {
      await api.undo({ kind: last.row.kind ?? '', rowId: last.row.rowId, action: last.action });
      // Show the row that was undone, wherever it sits now: after a skip the
      // previous index is a different row, after a reload it is not listed.
      let at = desk.rows.findIndex(r => key(r) === key(last.row));
      if (at < 0) {
        desk.rows.splice(desk.i, 0, last.row);
        at = desk.i;
      }
      desk.skipped.delete(key(last.row));
      desk.i = at;
      desk.last = null;
      desk.status = null;
      refreshProgress();
    } catch (e) {
      desk.status = api.messageOf(e);
    } finally {
      desk.busy = false;
      rerender();
    }
  }, [desk, refreshProgress]);

  // A new filter: the skipped rows were skipped under the old one. The desk
  // reloads when it is on screen; the list leaves it stale until then.
  const setKind = useCallback((k: api.Kind | '') => {
    kindRef.current = k;
    desk.skipped.clear();
    desk.stale = true;
    setKindState(k);
  }, [desk]);

  const value = useMemo<Review>(() => ({
    desk, row: desk.rows[desk.i], legal, kind, setKind, progress, load, decide, pass, skip, undo,
    // version: the desk record changed in place
  }), [version, desk, legal, kind, setKind, progress, load, decide, pass, skip, undo]);

  return <ReviewContext.Provider value={value}>{children}</ReviewContext.Provider>;
}
