import type { HistoryEvent } from '../api/client';
import { describe } from '../lib/events';

/** History entries, newest first. onScreenRowId: the desk's row, or null in the list. */
export function EventList({ events, onScreenRowId, large }: {
  events: HistoryEvent[];
  onScreenRowId: number | null;
  large?: boolean;
}) {
  return (
    <ol className={'list-none m-0 p-0 ' + (large ? 'text-[14px]' : 'text-[13px]')}>
      {events.map(ev => {
        const v = describe(ev, onScreenRowId);
        return (
          <li key={ev.id} data-warn={v.warn || undefined}
              className="py-2 border-b border-line last:border-b-0">
            <time className="text-muted tabular mr-2 whitespace-nowrap">{v.when}</time>
            <span className={'font-semibold ' + (v.warn ? 'text-reject' : '')}>{v.what}</span>
            {' · '}{v.by}
            {v.lines.map((t, k) => <p key={k} className="text-muted mt-0.5 mb-0 break-words">{t}</p>)}
          </li>
        );
      })}
    </ol>
  );
}
