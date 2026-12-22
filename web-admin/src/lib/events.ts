// review_event (006_review_history.sql) as the desk words it.
import type { HistoryEvent } from '../api/client';
import { citation } from './citation';

export const EVENT_LABEL: Record<string, string> = {
  qa_pass: 'Уншилт зөв гэж шалгасан',
  approve: 'Баталгаажуулсан',
  reject: 'Татгалзсан',
  undo_qa_pass: 'Шалгалтыг цуцалсан',
  undo_approve: 'Баталгаажуулалтыг цуцалсан',
  undo_reject: 'Татгалзлыг цуцалсан',
  edit: 'Шийдвэрийн мэдээллийг зассан',
  claim_edited: 'Шийдвэр гарсны дараа утга өөрчлөгдсөн',
  removed: 'Мөрийг устгасан',
  carried_over: 'Дахин ачаалахад шийдвэр хадгалагдсан',
};
const DECISIONS = new Set(['qa_pass', 'approve', 'reject']);

/**
 * A reload removes every row and carries each decision over to the re-parsed
 * row; that removal is routine and its carried_over entry already says so.
 * A removal whose decision was not carried over (lost) is what matters.
 */
export const shown = (ev: HistoryEvent) => !(ev.event === 'removed' && ev.source === 'load' && !ev.lost);

export function when(at: string | null): string {
  const d = new Date(at ?? '');
  if (isNaN(d.getTime())) return at ?? '';
  const p = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`;
}

export interface EventView {
  when: string;
  what: string;
  by: string;
  warn: boolean;
  lines: string[];
}

/** onScreenRowId: the queue row on the desk, or null in the list. */
export function describe(ev: HistoryEvent, onScreenRowId: number | null): EventView {
  const lost = ev.event === 'removed' && ev.lost;
  const what = lost ? 'Дахин ачаалахад шийдвэр алдагдсан' : (EVENT_LABEL[ev.event ?? ''] ?? ev.event ?? '');
  const by = ev.source === 'load'
    ? 'дахин ачаалалт'
    : (ev.actorName || ev.actor || '') + (ev.source === 'db' ? ' — өгөгдлийн сангаас шууд' : '');
  // On the desk the row itself is on screen: name the claim only when the
  // event is about another row of the provision (a sibling, or the row a
  // reload replaced).
  const claim = onScreenRowId !== null
    ? (ev.rowId === onScreenRowId ? '' : ev.value ?? '')
    : [citation(ev), ev.lawName || ev.lawId].join(' · ') + (ev.value ? ' — ' + ev.value : '');
  const lines = [
    claim,
    ev.reason ? '“' + ev.reason + '”' : '',
    lost ? 'Дахин уншихад утга нь өөрчлөгдсөн эсвэл заалт хасагдсан тул өмнөх шийдвэр шинэ мөрөнд шилжээгүй.' : '',
    ev.textChanged && DECISIONS.has(ev.event ?? '') ? 'Тухайн үеийн хуулийн бичвэр одоогийнхоос өөр байсан.' : '',
  ].filter(Boolean);
  return { when: when(ev.at), what, by, warn: lost || ev.source === 'db' || ev.event === 'claim_edited', lines };
}
