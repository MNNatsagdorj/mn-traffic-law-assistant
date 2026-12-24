// The search field, the filter and the not-read states the Дүрэм and
// Торгууль pages share.
import { Fragment, useEffect, useId, useMemo, useRef, useState, type KeyboardEvent, type ReactNode } from 'react';
import { CheckIcon, ChevronIcon } from '../ui/icons';

/** Lower case, one space: what a search compares. */
export function fold(text: string | null | undefined): string {
  return (text ?? '').toLowerCase().replace(/\s+/g, ' ').trim();
}

export function SearchField({ label, placeholder, value, onChange }: {
  label: string; placeholder: string; value: string; onChange: (value: string) => void;
}) {
  return (
    <div className="field-box relative flex items-center bg-card border border-field rounded-xl transition-colors">
      <span className="pl-3.5 text-muted" aria-hidden>
        <svg className="w-4 h-4" fill="none" stroke="currentColor" strokeWidth={1.75} viewBox="0 0 24 24">
          <circle cx="11" cy="11" r="7" />
          <path d="M20 20l-3.5-3.5" strokeLinecap="round" />
        </svg>
      </span>
      <input type="search" aria-label={label} placeholder={placeholder} value={value}
             onChange={e => onChange(e.target.value)}
             className="w-full h-11 bg-transparent px-2.5 text-[16px] placeholder:text-muted/75 focus:outline-none" />
    </div>
  );
}

export interface Choice { value: string; label: string; badge?: string }

/**
 * The number of a provision or a chapter, as on the rows below. In a list,
 * every badge is as wide as the widest (in digits), so the names line up.
 */
function Badge({ children, digits }: { children: ReactNode; digits?: number }) {
  return (
    <span className="tabular shrink-0 inline-block text-center text-[13px] font-bold px-1.5 py-0.5 rounded bg-tint text-accent"
          style={digits ? { minWidth: `calc(${digits}ch + 0.75rem)` } : undefined}>
      {children}
    </span>
  );
}

/**
 * One of a list, or all of it. Not a native <select>: its list is the
 * browser's own popup, which on a desktop (and a phone emulated on one) runs
 * past the page with names too long for it. This list opens in the page, as
 * wide as the field, and long names wrap. A listbox to assistive technology:
 * arrows move, Enter chooses, Escape and a tap outside close it.
 */
export function Filter({ label, all, value, options, onChange }: {
  label: string; all: string; value: string; options: Choice[];
  onChange: (value: string) => void;
}) {
  const id = useId();
  const items: Choice[] = useMemo(() => [{ value: '', label: all }, ...options], [all, options]);
  const digits = Math.max(0, ...options.map(o => o.badge?.length ?? 0));
  const chosen = Math.max(0, items.findIndex(o => o.value === value));
  const [open, setOpen] = useState(false);
  const [active, setActive] = useState(chosen);
  const root = useRef<HTMLDivElement>(null);
  const button = useRef<HTMLButtonElement>(null);
  const list = useRef<HTMLUListElement>(null);

  useEffect(() => {
    if (!open) return;
    // The page scrolls only as far as it must to show the whole list.
    list.current?.scrollIntoView?.({ block: 'nearest' });
    list.current?.focus({ preventScroll: true });
    const away = (e: PointerEvent) => {
      if (!root.current?.contains(e.target as Node)) setOpen(false);
    };
    document.addEventListener('pointerdown', away);
    return () => document.removeEventListener('pointerdown', away);
  }, [open]);

  useEffect(() => {
    if (open) document.getElementById(`${id}-${active}`)?.scrollIntoView?.({ block: 'nearest' });
  }, [open, active, id]);

  const show = () => { setActive(chosen); setOpen(true); };
  const close = () => { setOpen(false); button.current?.focus(); };
  const choose = (at: number) => { onChange(items[at].value); close(); };

  const onButtonKey = (e: KeyboardEvent<HTMLButtonElement>) => {
    if (e.key === 'ArrowDown' || e.key === 'ArrowUp') { e.preventDefault(); show(); }
  };
  const onListKey = (e: KeyboardEvent<HTMLUListElement>) => {
    const last = items.length - 1;
    const moves: Record<string, () => number> = {
      ArrowDown: () => Math.min(active + 1, last), ArrowUp: () => Math.max(active - 1, 0),
      Home: () => 0, End: () => last,
    };
    if (moves[e.key]) { e.preventDefault(); setActive(moves[e.key]()); }
    else if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); choose(active); }
    else if (e.key === 'Escape') { e.preventDefault(); close(); }
    else if (e.key === 'Tab') setOpen(false);
  };

  const current = items[chosen];
  return (
    <div ref={root} className="relative">
      <button ref={button} type="button" aria-haspopup="listbox" aria-expanded={open} aria-controls={`${id}-list`}
              aria-labelledby={`${id}-label ${id}-badge ${id}-value`} onClick={() => (open ? setOpen(false) : show())}
              onKeyDown={onButtonKey}
              className="press w-full h-11 flex items-center gap-2.5 rounded-xl border border-field bg-card pl-3.5 pr-3 text-left text-[16px] text-ink hover:border-accent/50">
        <span id={`${id}-label`} className="sr-only">{label}</span>
        {current.badge && <span id={`${id}-badge`} className="contents"><Badge>{current.badge}</Badge></span>}
        <span id={`${id}-value`} className="flex-1 min-w-0 truncate">{current.label}</span>
        <ChevronIcon className={'w-4 h-4 text-muted shrink-0 transition-transform duration-200 ease-out '
          + (open ? 'rotate-180' : '')} />
      </button>
      {open && (
        <ul ref={list} id={`${id}-list`} role="listbox" tabIndex={-1} aria-label={label}
            aria-activedescendant={`${id}-${active}`} onKeyDown={onListKey}
            className="appear origin-top absolute z-20 inset-x-0 top-full mt-1.5 py-1 max-h-[min(60vh,26rem)] overflow-y-auto overscroll-contain rounded-xl border border-line bg-card shadow-lg shadow-black/10 dark:shadow-black/40 focus:outline-none">
          {items.map((o, i) => (
            <li key={o.value || '*'} id={`${id}-${i}`} role="option" aria-selected={i === chosen}
                onClick={() => choose(i)} onPointerMove={() => setActive(i)}
                className={'flex items-start gap-2.5 min-h-11 px-3.5 py-2.5 text-[15px] leading-[1.45] cursor-pointer select-none '
                  + (i === active ? 'bg-elevated ' : '') + (i === chosen ? 'font-semibold text-ink' : 'text-ink')}>
              {o.badge && <span className="mt-px"><Badge digits={digits}>{o.badge}</Badge></span>}
              <span className="flex-1 min-w-0 break-words">{o.label}</span>
              <CheckIcon className={'w-4 h-4 shrink-0 mt-[3px] text-accent ' + (i === chosen ? '' : 'invisible')} />
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}

/** The text with every place the search matched marked. */
export function Marked({ text, query }: { text: string; query: string }) {
  const q = query.trim();
  if (!q) return <>{text}</>;
  const pattern = new RegExp(`(${q.replace(/[.*+?^${}()|[\]\\]/g, '\\$&').replace(/\s+/g, '\\s+')})`, 'giu');
  const pieces = text.split(pattern);
  return (
    <>
      {pieces.map((piece, i) => i % 2 === 1
        ? <mark key={i} className="bg-amber-tint text-ink rounded-sm">{piece}</mark>
        : <Fragment key={i}>{piece}</Fragment>)}
    </>
  );
}

/**
 * "12.1. Суурин газарт ..." → "Суурин газарт ...": the number is already on
 * the badge. An item's line, "1.2.2. ...", keeps its number.
 */
export function withoutNumber(line: string, number: string | null | undefined): string {
  if (!number || !line.startsWith(number + '.')) return line;
  const rest = line.slice(number.length + 1);
  return /^\d/.test(rest) ? line : rest.trimStart();
}

/** The first line of a provision that the search matched, or its first line. */
export function previewLine(text: string, query: string): string {
  const lines = text.split('\n');
  const q = fold(query);
  return (q && lines.find(line => fold(line).includes(q))) || lines[0] || '';
}

/** Characters of a line that two clamped lines on a phone show before a match. */
const LEAD = 48;

/**
 * A long line that matches far in, cut to start a few words before the
 * match, so that the mark is inside the two lines a closed row shows. Any
 * other line is given back as it is.
 */
export function nearMatch(line: string, query: string): string {
  const q = fold(query);
  if (!q) return line;
  const flat = line.replace(/\s+/g, ' ');
  const at = flat.toLowerCase().indexOf(q);
  if (at <= LEAD) return line;
  const cut = flat.lastIndexOf(' ', at - 12);
  return '…' + flat.slice(cut < 0 ? at : cut + 1);
}

/**
 * A row's summary line, marked: from near the match while the row is closed,
 * whole once it is open (the hidden one is display:none, so it is read once).
 */
export function Preview({ line, query }: { line: string; query: string }) {
  const near = nearMatch(line, query);
  if (near === line) return <Marked text={line} query={query} />;
  return (
    <>
      <span className="group-open:hidden"><Marked text={near} query={query} /></span>
      <span className="hidden group-open:inline"><Marked text={line} query={query} /></span>
    </>
  );
}

export function Loading() {
  return <p className="px-4 py-6 text-center text-[15px] text-muted">Уншиж байна…</p>;
}

export function ReadFailed({ onRetry }: { onRetry: () => void }) {
  return (
    <div className="px-4 py-6 flex flex-col items-center gap-3 text-center">
      <p role="alert" className="text-[15px] text-muted">Мэдээллийг уншиж чадсангүй. Сүлжээгээ шалгаад дахин оролдоно уу.</p>
      <button type="button" onClick={onRetry}
              className="h-11 px-4 rounded-lg border border-line bg-surface text-[14px] font-medium hover:border-accent/50 press">
        Дахин оролдох
      </button>
    </div>
  );
}

export function Nothing({ children }: { children: ReactNode }) {
  return <p className="px-4 py-6 text-center text-[15px] text-muted">{children}</p>;
}
