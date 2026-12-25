import { useEffect, useRef, useState } from 'react';
import { AlertIcon, CheckIcon, ShieldIcon, SpinnerIcon, StopIcon } from '../ui/icons';
import { AnswerCard, grounded } from './AnswerCard';
import { useAsk, type Turn } from './AskContext';
import { DraftView } from './DraftView';
import { FoundList } from './FoundList';
import { OfferCard } from './OfferCard';

/** Seconds since {@code since}, ticking while mounted. */
function useElapsed(since: number): number {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(timer);
  }, []);
  return Math.max(0, Math.floor((now - since) / 1000));
}

/** Turns already shown once, so coming back to the tab does not play their entrance again. */
const shown = new Set<number>();

/** One question and, under it, its answer or what is known of it so far. */
export function TurnView({ turn }: { turn: Turn }) {
  const { retry, take, stop, busy } = useAsk();
  const top = useRef<HTMLDivElement>(null);

  // Motion marks what is new while the reader is here: the question just
  // asked, then each card that takes the place of the one before (the answer
  // after the working card, the working card again after a retry). A turn
  // shown again after a tab switch is simply there.
  const [fresh] = useState(() => !shown.has(turn.id));
  const [statusAtMount] = useState(turn.status);
  const [foundAtMount] = useState(turn.found.length > 0);
  useEffect(() => { shown.add(turn.id); }, [turn.id]);

  // What the search found, under the answer's slot. Under an answer, only what
  // the answer does not cite: what it cites is in its sources already.
  const answered = turn.status === 'done' && turn.answer != null && grounded(turn.answer);
  const cited = new Set(answered ? (turn.answer?.citations ?? []).map(c => c.chunkId) : []);
  const found = turn.found.filter(h => !cited.has(h.chunkId));

  // A new question starts at the top of the view; the answer then grows
  // under it without the page jumping to its end.
  useEffect(() => {
    const still = typeof matchMedia === 'function' && matchMedia('(prefers-reduced-motion: reduce)').matches;
    top.current?.scrollIntoView?.({ block: 'start', behavior: still ? 'auto' : 'smooth' });
  }, []);

  const heard = turn.status === 'pending' ? 'Хариулт бэлтгэж байна.'
    : turn.status === 'done' ? 'Хариулт бэлэн боллоо.'
    : turn.status === 'error' ? turn.error?.message ?? ''
    : 'Хариулт хүлээхийг зогсоолоо.';

  return (
    <div ref={top} className={'space-y-3 scroll-mt-2' + (fresh ? ' enter' : '')} data-testid="turn">
      <div className="flex justify-end">
        <p className="max-w-[85%] bg-primary text-white text-[16px] leading-[1.5] px-4 py-2.5 rounded-2xl rounded-br-md whitespace-pre-wrap break-words">
          {turn.question}
        </p>
      </div>

      {/* What a screen reader is told; the card itself is read on demand. */}
      <p role="status" className="sr-only">{heard}</p>

      {/* First, above the answer it may stand in for, which grows under it. */}
      {turn.offer && !turn.offerTaken && (
        <OfferCard offer={turn.offer} writing={turn.status === 'pending'}
                   disabled={busy && turn.status !== 'pending'} onTake={() => take(turn.id)} />
      )}

      {/* Keyed by status, so each card that takes the slot is a new element and plays its entrance. */}
      <div key={turn.status} className={turn.status !== statusAtMount ? 'enter' : undefined}>
        {turn.status === 'pending' && <Working turn={turn} onStop={stop} />}
        {turn.status === 'done' && turn.answer && <AnswerCard answer={turn.answer} />}
        {turn.status === 'error' && turn.error && (
          <div className="bg-card border border-line rounded-card p-4 flex items-start gap-3">
            <span className="w-7 h-7 rounded-lg bg-danger-tint text-danger flex items-center justify-center shrink-0">
              <AlertIcon className="w-4 h-4" />
            </span>
            <div className="min-w-0 space-y-2.5">
              <p role="alert" className="text-[16px] leading-[1.55]">{turn.error.message}</p>
              {turn.error.kind !== 'rejected' && turn.error.kind !== 'gone' && (
                <button
                  type="button"
                  onClick={() => retry(turn.id)}
                  disabled={busy}
                  className="h-11 px-4 rounded-lg border border-line bg-surface text-[14px] font-medium hover:border-accent/50 press disabled:opacity-50"
                >
                  Дахин оролдох
                </button>
              )}
            </div>
          </div>
        )}
        {turn.status === 'stopped' && (
          <div className="bg-card border border-line rounded-card px-4 py-3 flex items-center justify-between gap-3">
            <p className="text-[15px] text-muted">
              {turn.offerTaken
                ? 'Хянагдсан хариултыг сонгосон тул энэ хариултыг зогсоолоо.'
                : 'Хариулт хүлээхийг зогсоолоо.'}
            </p>
            <button
              type="button"
              onClick={() => retry(turn.id)}
              disabled={busy}
              className="h-11 px-4 rounded-lg border border-line bg-surface text-[14px] font-medium hover:border-accent/50 press disabled:opacity-50 shrink-0"
            >
              Дахин асуух
            </button>
          </div>
        )}
      </div>

      {/* It comes while the answer is written: new news then, so it enters. */}
      {found.length > 0 && (
        <FoundList hits={found} others={answered} waiting={turn.status === 'pending'}
                   className={foundAtMount ? undefined : 'enter'} />
      )}
    </div>
  );
}

/**
 * While the backend works. The steps are its own reports. Once the model
 * writes, its text so far takes the steps' place, under the step it is at:
 * the backend sends it without any figure it has not checked, and the
 * checked answer then takes this card's place.
 */
function Working({ turn, onStop }: { turn: Turn; onStop: () => void }) {
  const seconds = useElapsed(turn.startedAt);
  const steps = ['Асуултыг хүлээн авлаа', ...turn.steps];
  // What was there when the card appeared came with it; what the backend
  // reports afterwards slides in under it.
  const [known] = useState(steps.length);
  const [waitedAtMount] = useState(() => Date.now() - turn.startedAt >= 20_000);
  return (
    <div className="bg-card border border-line rounded-card overflow-hidden">
      <div className="p-4 space-y-3">
        <div className="flex items-center gap-2">
          <span className="w-5 h-5 rounded-md bg-tint text-accent flex items-center justify-center shrink-0">
            <ShieldIcon className="w-3 h-3" />
          </span>
          <span className="text-[13px] font-semibold text-muted">Замын Хууль · Хариулт бэлтгэж байна</span>
        </div>
        {turn.draft ? (
          <>
            <p className="step-enter flex items-center gap-2 text-[14px] text-muted">
              <SpinnerIcon className="w-3.5 h-3.5 text-accent shrink-0" />
              <span>{steps.at(-1)}</span>
            </p>
            <DraftView draft={turn.draft} />
          </>
        ) : (
          <ol className="space-y-1.5">
            {steps.map((step, i) => {
              const current = i === steps.length - 1;
              return (
                <li key={i} className={(i >= known ? 'step-enter ' : '') + 'flex items-center gap-2 text-[15px] '
                  + (current ? 'text-ink' : 'text-muted')}>
                  {current
                    ? <SpinnerIcon className="w-3.5 h-3.5 text-accent shrink-0" />
                    : <CheckIcon className={'w-3.5 h-3.5 text-success shrink-0' + (i >= known - 1 ? ' swap-in' : '')} />}
                  <span>{step}</span>
                </li>
              );
            })}
          </ol>
        )}
        {seconds >= 20 && !turn.draft && (
          <p className={'text-[14px] text-muted leading-[1.5]' + (waitedAtMount ? '' : ' step-enter')}>
            Хариултыг хуулийн заалттай тулган шалгадаг тул хэдэн минут болж магадгүй.
          </p>
        )}
      </div>
      <div className="px-4 py-1 border-t border-line bg-surface/60 flex items-center justify-between gap-3">
        <span className="tabular text-[13px] text-muted" aria-hidden>
          {Math.floor(seconds / 60)}:{String(seconds % 60).padStart(2, '0')}
        </span>
        <button
          type="button"
          onClick={onStop}
          className="inline-flex items-center gap-1.5 h-11 px-3 -mr-3 rounded-lg text-[14px] font-medium text-muted hover:text-ink press"
        >
          <StopIcon className="w-3.5 h-3.5" />
          Зогсоох
        </button>
      </div>
    </div>
  );
}
