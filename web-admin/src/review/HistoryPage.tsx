// Everyone's recent decisions, newest first, paged back by id. No decisions
// are taken here: the desk's number keys are not listening.
import { useCallback, useEffect, useRef, useState } from 'react';
import * as api from '../api/client';
import { shown } from '../lib/events';
import { EventList } from './EventList';
import { useReview } from './ReviewContext';

export const LOG_PAGE = 50;

export function HistoryPage() {
  const { kind } = useReview();
  const [mine, setMine] = useState(false);
  const [log, setLog] = useState<api.HistoryEvent[]>([]);
  const [more, setMore] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);
  const seq = useRef(0);
  const logRef = useRef(log);
  logRef.current = log;

  const load = useCallback(async (next: boolean) => {
    const n = ++seq.current;
    const current = logRef.current;
    setLoading(true);
    try {
      const got = await api.history({
        kind, mine, limit: LOG_PAGE,
        before: next && current.length ? current[current.length - 1].id : undefined,
      });
      if (n !== seq.current) return;           // a newer request won
      setLog(next ? current.concat(got) : got);
      setMore(got.length === LOG_PAGE);
      setError(null);
    } catch (e) {
      if (n !== seq.current) return;
      setError(api.messageOf(e));
      if (!next) { setLog([]); setMore(false); }
    } finally {
      if (n === seq.current) setLoading(false);
    }
  }, [kind, mine]);

  useEffect(() => { void load(false); }, [load]);

  const items = log.filter(shown);
  return (
    <div className="flex-1 overflow-y-auto">
      {error && (
        <p role="alert" className="m-0 px-6 py-2.5 bg-warn-bg text-reject border-b border-reject text-[14px]">{error}</p>
      )}
      <section aria-label="Шийдвэрийн түүх" className="max-w-[110ch] mx-auto p-4 sm:p-6">
        <div className="flex items-center gap-4 mb-3">
          <h2 className="text-[13px] font-semibold text-muted m-0">Шийдвэрийн түүх</h2>
          <label className="ml-auto text-[13px] text-muted inline-flex items-center gap-1.5">
            <input type="checkbox" checked={mine} onChange={e => setMine(e.target.checked)} />
            Зөвхөн миний
          </label>
        </div>
        <div className="bg-card border border-line rounded-card px-5 py-2">
          {items.length
            ? <EventList events={items} onScreenRowId={null} large />
            : !more && <p className="text-muted text-[14px] py-3 m-0">
                {loading ? 'Ачаалж байна…' : error ?? 'Бичлэг байхгүй байна.'}
              </p>}
        </div>
        {more && (
          <button type="button" onClick={() => void load(true)} disabled={loading}
                  className="mt-3.5 h-9 px-4 rounded-lg border border-line bg-card text-[13px] font-medium hover:bg-elevated disabled:opacity-50 press">
            Цааш
          </button>
        )}
      </section>
    </div>
  );
}
