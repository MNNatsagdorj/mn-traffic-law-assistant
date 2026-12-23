// The search field, the filter and the not-read states the Дүрэм and
// Торгууль pages share.
import { Fragment, type ReactNode } from 'react';

/** Lower case, one space: what a search compares. */
export function fold(text: string | null | undefined): string {
  return (text ?? '').toLowerCase().replace(/\s+/g, ' ').trim();
}

export function SearchField({ label, placeholder, value, onChange }: {
  label: string; placeholder: string; value: string; onChange: (value: string) => void;
}) {
  return (
    <div className="relative flex items-center bg-card border border-line rounded-xl focus-within:border-accent transition-colors">
      <span className="pl-3.5 text-muted" aria-hidden>
        <svg className="w-4 h-4" fill="none" stroke="currentColor" strokeWidth={1.75} viewBox="0 0 24 24">
          <circle cx="11" cy="11" r="7" />
          <path d="M20 20l-3.5-3.5" strokeLinecap="round" />
        </svg>
      </span>
      <input type="search" aria-label={label} placeholder={placeholder} value={value}
             onChange={e => onChange(e.target.value)}
             className="w-full h-10 bg-transparent px-2.5 text-[16px] sm:text-[13.5px] placeholder:text-muted/75 focus:outline-none" />
    </div>
  );
}

export function Filter({ label, all, value, options, onChange }: {
  label: string; all: string; value: string; options: { value: string; label: string }[];
  onChange: (value: string) => void;
}) {
  return (
    <select aria-label={label} value={value} onChange={e => onChange(e.target.value)}
            className="w-full h-9 rounded-xl border border-line bg-card px-3 text-[16px] sm:text-[13px] text-ink focus:outline-none focus:border-accent">
      <option value="">{all}</option>
      {options.map(o => <option key={o.value} value={o.value}>{o.label}</option>)}
    </select>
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
  return <p className="px-4 py-6 text-center text-[13px] text-muted">Уншиж байна…</p>;
}

export function ReadFailed({ onRetry }: { onRetry: () => void }) {
  return (
    <div className="px-4 py-6 flex flex-col items-center gap-3 text-center">
      <p role="alert" className="text-[13px] text-muted">Мэдээллийг уншиж чадсангүй. Сүлжээгээ шалгаад дахин оролдоно уу.</p>
      <button type="button" onClick={onRetry}
              className="h-8 px-3 rounded-lg border border-line bg-surface text-[12.5px] font-medium hover:border-accent/50 transition-colors">
        Дахин оролдох
      </button>
    </div>
  );
}

export function Nothing({ children }: { children: ReactNode }) {
  return <p className="px-4 py-6 text-center text-[13px] text-muted">{children}</p>;
}
