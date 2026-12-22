import { useEffect, useState } from 'react';
import * as api from '../api/client';
import { shown } from '../lib/events';
import { EventList } from './EventList';

/**
 * What was decided on this provision before, and by whom, under the claim.
 * The decision does not depend on it, so a failure is said and nothing more.
 * An answer for a row the reviewer already left is dropped.
 */
export function ProvisionHistory({ row }: { row: api.QueueRow }) {
  const [state, setState] = useState<{ rowKey: string; events: api.HistoryEvent[] | null } | null>(null);
  const rowKey = row.kind + ':' + row.rowId;

  useEffect(() => {
    let live = true;
    api.provisionHistory(row.kind ?? '', row.rowId).then(
      events => { if (live) setState({ rowKey, events }); },
      () => { if (live) setState({ rowKey, events: null }); });
    return () => { live = false; };
  }, [row.kind, row.rowId, rowKey]);

  if (!state || state.rowKey !== rowKey) return null;
  if (state.events === null) {
    return <p className="mt-5 text-[13px] text-muted">Энэ заалтын түүхийг ачаалж чадсангүй.</p>;
  }
  const items = state.events.filter(shown);
  if (!items.length) return null;
  return (
    <section aria-label="Энэ заалтын түүх" className="mt-5 pt-3.5 border-t border-line">
      <h2 className="text-[13px] font-semibold text-muted mb-1">Энэ заалтын түүх</h2>
      <EventList events={items} onScreenRowId={row.rowId} />
    </section>
  );
}
