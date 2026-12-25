import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import {
  ask, AskError, isAbort, MAX_QUESTION_CHARS, MESSAGES, takeOffer,
  type Answer, type Draft, type Failure, type Hit, type Offer,
} from '../api/chat';

/** One question and what came of it. */
export interface Turn {
  id: number;
  question: string;
  status: 'pending' | 'done' | 'error' | 'stopped';
  /** What the backend reported doing, in order. */
  steps: string[];
  /** What the backend's search with the question found, before the answer. */
  found: Hit[];
  /** The answer's prose as it is written, until the checked answer takes its place. */
  draft: Draft | null;
  /** The question of a reviewed answer near this one, offered with its answer. */
  offer: Offer | null;
  /** The reader took that answer: a later turn shows it, and this one's was stopped if it was being written. */
  offerTaken: boolean;
  /**
   * This turn is a reviewed answer the reader took, offered with the answer
   * to {@code asked}: its question is the reviewed answer's.
   */
  taken: { asked: string; faqId: number } | null;
  answer: Answer | null;
  error: { kind: Failure; message: string } | null;
  startedAt: number;
}

interface Asking {
  turns: Turn[];
  /** A question is being answered: the backend answers one at a time for this page. */
  busy: boolean;
  /** False when the text cannot be asked (empty, too long, or busy). */
  submit: (text: string) => boolean;
  retry: (id: number) => void;
  /**
   * Takes the reviewed answer offered with turn {@code id}'s, as a new turn;
   * the answer being written for it, if it is, is stopped.
   */
  take: (id: number) => void;
  /** Stops waiting for the answer in progress. */
  stop: () => void;
  /** A clean page: the questions and answers are gone, nothing is kept. */
  reset: () => void;
}

const AskContext = createContext<Asking | null>(null);

/** The backend's step while a question waits its turn at the model (ChatService.WAITING). */
const WAITING = 'Дараалалд хүлээж байна';

/**
 * The steps with the new one added. A step repeated is not added twice, and
 * a new count of the questions ahead replaces the old one: "2 ahead", "1
 * ahead" is one line that counts down, not two that look like work done.
 */
export function withStep(steps: string[], step: string): string[] {
  const last = steps.at(-1);
  if (last === step) return steps;
  if (last?.startsWith(WAITING) && step.startsWith(WAITING)) return [...steps.slice(0, -1), step];
  return [...steps, step];
}

/** What a turn starts as, and starts again as when retried. */
const FRESH = { status: 'pending' as const, draft: null, answer: null, error: null };

/**
 * The thread. It lives above the pages, so looking at the help page does not
 * lose an answer, and only in memory, so closing the page does.
 */
export function AskProvider({ children }: { children: ReactNode }) {
  const [turns, setTurns] = useState<Turn[]>([]);
  const running = useRef<AbortController | null>(null);
  const nextId = useRef(1);

  const patch = useCallback((id: number, change: (t: Turn) => Partial<Turn>) => {
    setTurns(all => all.map(t => (t.id === id ? { ...t, ...change(t) } : t)));
  }, []);

  const run = useCallback((id: number, question: string, taken: Turn['taken']) => {
    const controller = new AbortController();
    running.current = controller;
    const answered = taken
      ? takeOffer(taken.asked, taken.faqId, controller.signal)
      : ask(question, step => patch(id, t => ({ steps: withStep(t.steps, step) })), controller.signal,
          found => patch(id, () => ({ found })),
          draft => patch(id, () => ({ draft })),
          offer => patch(id, () => ({ offer })));
    answered
      .then(answer => patch(id, () => ({ status: 'done', answer, draft: null })))
      .catch((e: unknown) => {
        if (controller.signal.aborted || isAbort(e)) {
          patch(id, () => ({ status: 'stopped' }));
        } else if (e instanceof AskError) {
          patch(id, () => ({ status: 'error', error: { kind: e.kind, message: e.message } }));
        } else {
          patch(id, () => ({ status: 'error', error: { kind: 'failed', message: MESSAGES.failed } }));
        }
      })
      .finally(() => {
        if (running.current === controller) running.current = null;
      });
  }, [patch]);

  const submit = useCallback((text: string) => {
    const question = text.trim();
    if (!question || question.length > MAX_QUESTION_CHARS || running.current) return false;
    const id = nextId.current++;
    setTurns(all => [...all, {
      id, question, ...FRESH, steps: [], found: [], offer: null, offerTaken: false, taken: null, startedAt: Date.now(),
    }]);
    run(id, question, null);
    return true;
  }, [run]);

  const retry = useCallback((id: number) => {
    if (running.current) return;
    const turn = turns.find(t => t.id === id);
    if (!turn) return;
    // Asked again, the question is offered again, or not.
    patch(id, t => ({ ...FRESH, steps: [], found: [], startedAt: Date.now(),
      ...(t.taken ? {} : { offer: null, offerTaken: false }) }));
    run(id, turn.question, turn.taken);
  }, [turns, patch, run]);

  const take = useCallback((id: number) => {
    const turn = turns.find(t => t.id === id);
    if (!turn?.offer || turn.offerTaken) return;
    // Only the answer being written for this question gives way; another
    // question in progress is the reader's to wait for or stop.
    if (running.current && turn.status !== 'pending') return;
    running.current?.abort();
    const offer = turn.offer;
    const next = nextId.current++;
    const taken = { asked: turn.question, faqId: offer.faqId };
    setTurns(all => [...all.map(t => (t.id === id ? { ...t, offerTaken: true } : t)), {
      id: next, question: offer.question, ...FRESH, steps: [], found: [], offer: null, offerTaken: false, taken,
      startedAt: Date.now(),
    }]);
    run(next, offer.question, taken);
  }, [turns, run]);

  const stop = useCallback(() => running.current?.abort(), []);

  const reset = useCallback(() => {
    running.current?.abort();
    running.current = null;
    setTurns([]);
  }, []);

  // Leaving the site ends the request with it.
  useEffect(() => () => running.current?.abort(), []);

  const busy = turns.some(t => t.status === 'pending');
  const value = useMemo(() => ({ turns, busy, submit, retry, take, stop, reset }),
      [turns, busy, submit, retry, take, stop, reset]);
  return <AskContext.Provider value={value}>{children}</AskContext.Provider>;
}

export function useAsk(): Asking {
  const value = useContext(AskContext);
  if (!value) throw new Error('useAsk outside AskProvider');
  return value;
}
