// The verification desk. Two things are in tension on every screen, what the
// machine read and what the law says, so the layout is that opposition and
// nothing else competes with it. Number keys drive the decisions because the
// reviewer's keyboard is Cyrillic and letter shortcuts would land on the
// wrong key.
import { useEffect, useLayoutEffect, useRef, useState } from 'react';
import { citation, safeUrl } from '../lib/citation';
import { highlight } from '../lib/highlight';
import { ProvisionHistory } from './ProvisionHistory';
import { RejectDialog } from './RejectDialog';
import { useReview } from './ReviewContext';

export function DeskPage() {
  const review = useReview();
  const { desk, row, legal, load } = review;
  const [rejecting, setRejecting] = useState(false);

  // First visit, or the filter changed (here or while the list was open).
  useEffect(() => {
    if (desk.stale) void load();
  }, [desk.stale, review.kind, load]);

  // Number keys, unless the reviewer is typing or the reject dialog is open.
  const keys = useRef(review);
  keys.current = review;
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (rejecting || e.ctrlKey || e.altKey || e.metaKey) return;
      const t = e.target as HTMLElement | null;
      if (t && (t.tagName === 'INPUT' || t.tagName === 'SELECT' || t.tagName === 'TEXTAREA')) return;
      const r = keys.current;
      const act = { '1': r.pass, '2': () => { if (r.row && !r.desk.busy) setRejecting(true); },
                    '3': r.skip, '0': r.undo }[e.key];
      if (act) {
        e.preventDefault();
        void act();
      }
    };
    addEventListener('keydown', onKey);
    return () => removeEventListener('keydown', onKey);
  }, [rejecting]);

  return (
    <div className="flex-1 flex flex-col min-h-0">
      {desk.status && (
        <p role="alert" className="m-0 px-6 py-2.5 bg-warn-bg text-reject border-b border-reject text-[14px]">
          {desk.status}
        </p>
      )}
      <div className="h-0.5 bg-line" aria-hidden>
        <i className="block h-full bg-accent transition-[width] duration-200"
           style={{ width: row ? `${(desk.i / desk.rows.length) * 100}%` : 0 }} />
      </div>

      <div className="flex-1 overflow-y-auto">
        {row ? <Row /> : <Empty />}
      </div>

      <footer className="sticky bottom-0 bg-card border-t border-line px-4 sm:px-6 py-3 flex gap-2.5 items-center flex-wrap">
        <Key k="1" onClick={() => void review.pass()} disabled={!row || desk.busy}
             tone={legal ? 'approve' : 'qa'} label={legal ? 'Баталгаажуулах' : 'Уншилт зөв'} />
        <Key k="2" onClick={() => setRejecting(true)} disabled={!row || desk.busy} tone="reject" label="Буруу" />
        <Key k="3" onClick={review.skip} disabled={!row || desk.busy} label="Алгасах" />
        <Key k="0" onClick={() => void review.undo()} disabled={!desk.last || desk.busy} label="Буцаах" />
        <span data-testid="count" className="tabular text-muted text-[13px] min-w-[4.5rem]">
          {row ? `${desk.i + 1} / ${desk.rows.length}` : ''}
        </span>
        <span className="hidden md:inline ml-auto text-muted text-[13px]">
          {legal
            ? 'Энэ заалт зөв эсэх, одоо хүчинтэй эсэхийг баталгаажуулна.'
            : 'Систем хуулийн бичвэрийг зөв уншсан эсэхийг шалгана.'}
        </span>
      </footer>

      {rejecting && (
        <RejectDialog
          onCancel={() => setRejecting(false)}
          onReject={reason => {
            setRejecting(false);
            void review.decide('reject', reason.trim() || null);
          }}
        />
      )}
    </div>
  );
}

function Row() {
  const { row } = useReview();
  const mark = useRef<HTMLElement>(null);
  useLayoutEffect(() => {
    mark.current?.scrollIntoView?.({ block: 'center' });
  }, [row]);
  if (!row) return null;

  const url = safeUrl(row.sourceUrl);
  const cite = citation(row);
  const text = row.articleText ?? '';
  const hit = highlight(text, row.rawExcerpt);

  return (
    <div className="grid grid-cols-1 md:grid-cols-[320px_1fr] gap-4 p-4 sm:p-6 max-w-[1200px] mx-auto">
      <section aria-label="Системийн уншсан утга" className="bg-card border border-line rounded-card p-6">
        <div className="text-[12.5px] font-medium text-accent mb-6 flex flex-wrap gap-x-1">
          {url ? <a href={url} target="_blank" rel="noopener noreferrer" className="underline">{cite}</a> : <span>{cite}</span>}
          <span>· {row.lawName || row.lawId}</span>
        </div>
        <div className="font-serif text-[64px] leading-[0.9] tracking-[-0.02em] break-words">{row.value}</div>
        <div className="font-serif text-[17px] text-muted mt-1.5">{row.valueUnit}</div>
        <div className="mt-5 pt-3.5 border-t border-line text-muted text-[13px] break-words">{row.detail}</div>
        <div className="mt-3.5 font-serif text-[13px] leading-relaxed">{row.rawExcerpt}</div>
        <ProvisionHistory row={row} />
      </section>

      <section aria-label="Хуулийн бичвэр" className="bg-card border border-line rounded-card px-6 sm:px-9 py-7">
        <div className="text-[13.5px] font-semibold text-muted mb-4">{row.headingPath}</div>
        <div data-testid="article" className="font-serif text-[16px] leading-[1.75] whitespace-pre-wrap max-w-[74ch]">
          {hit ? (
            <>
              {hit.before}
              <mark ref={mark} className="bg-mark text-inherit border-b-2 border-accent px-0">{hit.match}</mark>
              {hit.after}
            </>
          ) : text}
        </div>
      </section>
    </div>
  );
}

function Empty() {
  const { desk } = useReview();
  const msg = desk.loading
    ? 'Ачаалж байна…'
    : desk.error ?? (desk.skipped.size
      ? `Хянах мөр үлдсэнгүй (${desk.skipped.size} мөр алгассан).`
      : 'Хянах мөр байхгүй байна.');
  return <p className="px-6 py-16 text-muted text-center">{msg}</p>;
}

function Key({ k, label, onClick, disabled, tone }: {
  k: string;
  label: string;
  onClick(): void;
  disabled?: boolean;
  tone?: 'approve' | 'reject' | 'qa';
}) {
  const color = { approve: 'border-approve text-approve', reject: 'border-reject text-reject', qa: 'border-qa text-qa' };
  return (
    <button type="button" onClick={onClick} disabled={disabled}
            className={'inline-flex items-center h-10 px-4 rounded-lg border bg-card text-[14px] font-medium '
              + 'hover:bg-elevated disabled:opacity-40 disabled:cursor-not-allowed '
              + 'focus-visible:outline-2 focus-visible:outline-accent focus-visible:outline-offset-2 '
              + (tone ? color[tone] : 'border-line text-ink')}>
      <b className="font-bold text-muted mr-2 tabular" aria-hidden>{k}</b>{label}
    </button>
  );
}
