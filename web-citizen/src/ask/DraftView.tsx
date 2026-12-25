import { useEffect, useState, type ReactNode } from 'react';
import type { Draft } from '../api/chat';

/** The draft's texts in the order the model writes them (the schema's field order). */
function texts(d: Draft): string[] {
  const all: string[] = [];
  if (d.situationSummary) all.push(d.situationSummary);
  all.push(...d.immediateSteps);
  for (const o of d.options) {
    if (o.labelMn) all.push(o.labelMn);
    if (o.descriptionMn) all.push(o.descriptionMn);
    if (o.costMn) all.push(o.costMn);
  }
  return all;
}

const still = () => typeof matchMedia === 'function' && matchMedia('(prefers-reduced-motion: reduce)').matches;

/** How often the typing moves on, and how much of what is waiting it shows each time. */
const TICK_MS = 33;
const SHARE = 10;

/**
 * How much of {@code text} to show: it is typed out, so text that arrives in
 * bursts (the backend sends what is written every 200 ms) reads as written at
 * an even pace. What waits is shown a tenth at a time, at least a character:
 * slow while the model is slow, catching up when a burst comes. Text that
 * changes other than at its end is typed again from where it changed. Under
 * reduced motion it is all there at once.
 */
export function useTyped(text: string): number {
  const [shown, setShown] = useState(() => (still() ? text.length : 0));
  const [before, setBefore] = useState(text);

  // Where the new text parts from the old, the typing goes back to.
  if (before !== text) {
    setBefore(text);
    let same = 0;
    const end = Math.min(before.length, text.length, shown);
    while (same < end && before.charCodeAt(same) === text.charCodeAt(same)) same++;
    if (same < shown) setShown(same);
  }

  const calm = still();
  useEffect(() => {
    if (calm || shown >= text.length) return;
    const timer = setTimeout(() => {
      setShown(n => Math.min(text.length, n + Math.max(1, Math.ceil((text.length - n) / SHARE))));
    }, TICK_MS);
    return () => clearTimeout(timer);
  }, [text, shown, calm]);

  return calm ? text.length : Math.min(shown, text.length);
}

/**
 * The answer while the model writes it: its summary, steps and options as
 * far as they are written, the caret at the end. The draft holds no figure
 * the backend has not checked against what the tools returned; the penalty,
 * deadlines and sources come only with the checked answer, which takes this
 * card's place. Said in words, so a reader does not act on a draft.
 */
export function DraftView({ draft }: { draft: Draft }) {
  const parts = texts(draft);
  // Joined by a character no field holds, so a field's end counts as a change.
  const typed = useTyped(parts.join('\u0000'));

  // What of each part is shown: the parts before the typing's place whole,
  // the one it is in as far as it is, none after.
  let at = 0;
  const seen = parts.map(p => {
    const from = at;
    at += p.length + 1;
    return typed <= from ? null : p.slice(0, typed - from);
  });
  const lastShown = seen.reduce((last, s, i) => (s != null ? i : last), -1);
  const caret = (i: number) => (i === lastShown ? <span aria-hidden className="caret" /> : null);

  let i = 0;
  const next = () => i++;
  const summary = draft.situationSummary ? next() : -1;
  const steps = draft.immediateSteps.map(next);
  const options = draft.options.map(o => ({
    label: o.labelMn ? next() : -1, description: o.descriptionMn ? next() : -1, cost: o.costMn ? next() : -1,
  }));
  const has = (k: number) => k >= 0 && seen[k] != null;

  return (
    <div data-testid="draft" aria-busy="true" className="space-y-4">
      {has(summary) && (
        <p className="text-[16px] leading-[1.65] whitespace-pre-line break-words">{seen[summary]}{caret(summary)}</p>
      )}
      {steps.some(has) && (
        <Part title="Одоо хийх зүйл">
          <ol className="space-y-2">
            {steps.filter(has).map((k, n) => (
              <li key={k} className="flex items-start gap-2.5">
                <span aria-hidden className="tabular w-6 h-6 rounded-md bg-tint text-accent text-[13px] font-bold flex items-center justify-center shrink-0 mt-px">
                  {n + 1}
                </span>
                <span className="text-[16px] leading-[1.55] whitespace-pre-line break-words min-w-0">{seen[k]}{caret(k)}</span>
              </li>
            ))}
          </ol>
        </Part>
      )}
      {options.some(o => has(o.label) || has(o.description)) && (
        <Part title="Боломжит сонголтууд">
          <ul className="space-y-2">
            {options.map((o, n) => (has(o.label) || has(o.description)) && (
              <li key={n} className="rounded-xl border border-line px-3 py-2.5 space-y-1">
                {has(o.label) && (
                  <p className="text-[16px] font-semibold leading-snug break-words">{seen[o.label]}{caret(o.label)}</p>
                )}
                {has(o.description) && (
                  <p className="text-[15px] leading-[1.55] whitespace-pre-line break-words">{seen[o.description]}{caret(o.description)}</p>
                )}
                {has(o.cost) && (
                  <p className="text-[14px] leading-[1.5] text-muted break-words">
                    Зардал: <span className="text-ink">{seen[o.cost]}</span>{caret(o.cost)}
                  </p>
                )}
              </li>
            ))}
          </ul>
        </Part>
      )}
      <p className="text-[13px] leading-[1.55] text-muted">
        Бичиж байна. Тоо, хугацааг хуулийн заалттай тулгаж шалгасны дараа харуулна; шалгасан хариулт энэ бичвэрийн
        оронд гарна.
      </p>
    </div>
  );
}

function Part({ title, children }: { title: string; children: ReactNode }) {
  return (
    <section className="space-y-2">
      <h3 className="text-[14px] font-semibold tracking-[0.01em] text-muted">{title}</h3>
      {children}
    </section>
  );
}
