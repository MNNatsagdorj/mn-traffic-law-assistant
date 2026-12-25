// The one way this site talks to the backend. Types come from the backend's
// own API description (api/openapi.json → schema.d.ts, `npm run gen:api`), so
// a changed record there is a type error here.
//
// Nothing is kept in this browser: a question and its answer live in memory
// until the page is closed.
import { sseParser, type SseEvent } from '../lib/sse';
import type { components } from './schema';

type Schemas = components['schemas'];
export type Answer = Schemas['AnswerContract'];
export type Penalty = Schemas['PenaltyRange'];
export type Deadline = Schemas['Deadline'];
export type Option = Schemas['Option'];
export type Citation = Schemas['Citation'];
export type Law = Schemas['Law'];
export type RuleBook = Schemas['RuleBook'];
export type Chapter = Schemas['Chapter'];
export type Clause = Schemas['Clause'];
export type FineBook = Schemas['FineBook'];
export type FineArticle = Schemas['FineArticle'];
export type FinePart = Schemas['FinePart'];
export type Sanction = Schemas['Sanction'];

/**
 * A provision the search with the question found (LawTools.SearchHit): the
 * law's own text as the database holds it, cut at a few hundred characters.
 * Typed here by hand: it comes in the stream's "found" event, which the API
 * description cannot describe.
 */
export interface Hit {
  chunkId: string;
  lawId: string;
  article: string | null;
  citation: string;
  text: string;
  lastAmendedYear: number | null;
}

/**
 * The answer's prose as the model writes it (AnswerDraft.Draft): the stream's
 * "draft" event, each one all of it so far. Shown while it is written; the
 * validated answer takes its place. It holds no figure the tools did not
 * return: the backend holds a number back until its unit is written and
 * checked, and stops the draft where one fails. Typed here by hand, as Hit is.
 */
export interface Draft {
  situationSummary: string | null;
  immediateSteps: string[];
  options: DraftOption[];
}

export interface DraftOption {
  labelMn: string | null;
  descriptionMn: string | null;
  costMn: string | null;
}

/**
 * The question of a reviewed answer near the one asked (the stream's "offer"
 * event, FaqService.Offered), which comes before anything else. Near is not
 * the same: the reader, who knows what they asked, takes its answer
 * ({@link takeOffer}) or leaves it, and the model's answer comes meanwhile.
 * Typed here by hand, as Hit is.
 */
export interface Offer {
  faqId: number;
  question: string;
}

/** ChatController.MAX_QUESTION_CHARS: both count UTF-16 units. */
export const MAX_QUESTION_CHARS = 2000;

/**
 * Why no answer came. Each is something else to the person asking: check the
 * network, come back later, wait a minute, shorten the question, try again,
 * ask again (a reviewed answer taken that is not given now).
 */
export type Failure = 'network' | 'unavailable' | 'busy' | 'rejected' | 'failed' | 'gone';

export const MESSAGES: Record<Failure, string> = {
  network: 'Сервертэй холбогдож чадсангүй. Сүлжээгээ шалгаад дахин оролдоно уу.',
  unavailable: 'Үйлчилгээ түр ажиллахгүй байна. Дараа дахин оролдоно уу.',
  busy: 'Хэт олон асуулт ирлээ. Нэг минутын дараа дахин оролдоно уу.',
  rejected: `Асуултаа ${MAX_QUESTION_CHARS} тэмдэгтэд багтаан бичнэ үү.`,
  failed: 'Хариулт авч чадсангүй. Дахин оролдоно уу.',
  gone: 'Энэ хянагдсан хариулт одоогоор өгөгдөхгүй байна. Асуултаа дахин асууна уу.',
};

export class AskError extends Error {
  readonly kind: Failure;
  /** Seconds the server asked to wait (429), if it said. */
  readonly retryAfter: number | null;
  constructor(kind: Failure, message?: string | null, retryAfter: number | null = null) {
    super(message || MESSAGES[kind]);
    this.kind = kind;
    this.retryAfter = retryAfter;
  }
}

/** The error of a request its own AbortSignal ended. Told by name: a DOMException is not always an Error. */
export function isAbort(e: unknown): boolean {
  return typeof e === 'object' && e !== null && (e as { name?: unknown }).name === 'AbortError';
}

/** The message of our own error body ({message}), which is written for the reader. */
async function serverMessage(r: Response): Promise<string | null> {
  const data = await r.json().catch(() => null);
  return data && typeof data.message === 'string' ? data.message : null;
}

async function refusal(r: Response): Promise<AskError> {
  if (r.status === 429) {
    const seconds = Number(r.headers.get('Retry-After'));
    return new AskError('busy', await serverMessage(r), Number.isFinite(seconds) && seconds > 0 ? seconds : null);
  }
  // 503 is the backend saying the model is down; 502 and 504 are a proxy
  // saying the backend is. To the reader both are "not now".
  if (r.status === 502 || r.status === 503 || r.status === 504) {
    return new AskError('unavailable', r.status === 503 ? await serverMessage(r) : null);
  }
  // A 400's own text is for developers ("text must be 1–2000 characters").
  if (r.status === 400 || r.status === 413) return new AskError('rejected');
  return new AskError('failed');
}

function field(json: string, name: string): string | null {
  try {
    const value = (JSON.parse(json) as Record<string, unknown>)[name];
    return typeof value === 'string' ? value : null;
  } catch {
    return null;
  }
}

/** The provisions of a "found" event; those without an id or a text are left out. */
function hits(json: string): Hit[] {
  try {
    const value = (JSON.parse(json) as { hits?: unknown }).hits;
    if (!Array.isArray(value)) return [];
    return value.filter((h): h is Hit => typeof h === 'object' && h !== null
      && typeof (h as Hit).chunkId === 'string' && typeof (h as Hit).text === 'string' && (h as Hit).text.trim() !== '');
  } catch {
    return [];
  }
}

const textOrNull = (v: unknown): string | null => (typeof v === 'string' && v.trim() !== '' ? v : null);

/** The question an "offer" event offers; null without an id or a question. */
function offer(json: string): Offer | null {
  try {
    const o = JSON.parse(json) as Record<string, unknown> | null;
    const question = textOrNull(o?.question);
    return o && Number.isSafeInteger(o.faqId) && question ? { faqId: o.faqId as number, question } : null;
  } catch {
    return null;
  }
}

/** The prose of a "draft" event; null when it holds none. */
function draft(json: string): Draft | null {
  try {
    const d = JSON.parse(json) as Record<string, unknown> | null;
    if (!d || typeof d !== 'object') return null;
    const steps = Array.isArray(d.immediateSteps) ? d.immediateSteps.map(textOrNull).filter((s): s is string => s !== null) : [];
    const options = (Array.isArray(d.options) ? d.options : [])
      .filter((o): o is Record<string, unknown> => typeof o === 'object' && o !== null)
      .map(o => ({ labelMn: textOrNull(o.labelMn), descriptionMn: textOrNull(o.descriptionMn), costMn: textOrNull(o.costMn) }))
      .filter(o => o.labelMn || o.descriptionMn || o.costMn);
    const summary = textOrNull(d.situationSummary);
    if (!summary && steps.length === 0 && options.length === 0) return null;
    return { situationSummary: summary, immediateSteps: steps, options };
  } catch {
    return null;
  }
}

/**
 * Asks one question. {@code onStep} is called with what the backend is doing
 * ("Хууль тогтоомжоос хайж байна") while it works, {@code onFound} with the
 * provisions its search with the question found, and {@code onDraft} with the
 * answer's prose as the model writes it, before the answer exists; the
 * promise resolves with the one validated answer, which takes the draft's
 * place. A draft holds no figure the backend has not checked: an amount shown
 * and then withdrawn has still been read. {@code onOffer} is called first,
 * when a reviewed answer is near the question, with its question.
 *
 * @throws AskError when no answer came; the abort error when {@code signal} fired
 */
export async function ask(text: string, onStep: (step: string) => void, signal?: AbortSignal,
                          onFound?: (found: Hit[]) => void, onDraft?: (draft: Draft) => void,
                          onOffer?: (offer: Offer) => void): Promise<Answer> {
  let r: Response;
  try {
    r = await fetch('/api/chat/stream', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Accept: 'text/event-stream' },
      body: JSON.stringify({ text }),
      signal,
    });
  } catch (e) {
    if (isAbort(e)) throw e;
    throw new AskError('network');
  }
  if (!r.ok) throw await refusal(r);

  const parser = sseParser();
  /** Reports progress; returns the answer once its event has arrived. */
  const take = (events: SseEvent[]): Answer | null => {
    let found: Answer | null = null;
    for (const e of events) {
      if (e.event === 'progress') {
        const step = field(e.data, 'step');
        if (step) onStep(step);
      } else if (e.event === 'found') {
        const found = hits(e.data);
        if (found.length > 0) onFound?.(found);
      } else if (e.event === 'draft') {
        const written = draft(e.data);
        if (written) onDraft?.(written);
      } else if (e.event === 'offer') {
        const offered = offer(e.data);
        if (offered) onOffer?.(offered);
      } else if (e.event === 'answer') {
        try {
          found = JSON.parse(e.data) as Answer;
        } catch {
          throw new AskError('failed');
        }
      } else if (e.event === 'error') {
        // The model server went away after the stream had started.
        throw new AskError('unavailable', field(e.data, 'message'));
      }
    }
    return found;
  };

  let answer: Answer | null = null;
  if (r.body) {
    const reader = r.body.getReader();
    const decoder = new TextDecoder();
    try {
      while (!answer) {
        const { done, value } = await reader.read();
        if (done) break;
        answer = take(parser.feed(decoder.decode(value, { stream: true })));
      }
    } catch (e) {
      if (e instanceof AskError || isAbort(e)) throw e;
      // The connection dropped while the answer was being prepared.
      throw new AskError('network');
    } finally {
      reader.cancel().catch(() => undefined);
    }
  } else {
    answer = take(parser.feed(await r.text()));
  }
  if (!answer || typeof answer !== 'object') throw new AskError('failed');
  return answer;
}

/**
 * The reviewed answer offered with the answer to {@code text}, which the
 * reader took in its place. The backend logs it as taken for that question.
 *
 * @throws AskError when it did not come ('gone': not given now); the abort error when {@code signal} fired
 */
export async function takeOffer(text: string, faqId: number, signal?: AbortSignal): Promise<Answer> {
  let r: Response;
  try {
    r = await fetch('/api/chat/reviewed', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Accept: 'application/json' },
      body: JSON.stringify({ text, faqId }),
      signal,
    });
  } catch (e) {
    if (isAbort(e)) throw e;
    throw new AskError('network');
  }
  // Retired, or its law changed, since it was offered.
  if (r.status === 404) throw new AskError('gone', await serverMessage(r));
  if (!r.ok) throw await refusal(r);
  const answer = (await r.json().catch(() => null)) as Answer | null;
  if (!answer || typeof answer !== 'object') throw new AskError('failed');
  return answer;
}

/** The laws the assistant answers from, by id. Empty when they could not be read. */
export async function laws(): Promise<Map<string, Law>> {
  try {
    const r = await fetch('/api/laws', { headers: { Accept: 'application/json' } });
    if (!r.ok) return new Map();
    const rows = (await r.json()) as Law[];
    const byId = new Map<string, Law>();
    for (const law of Array.isArray(rows) ? rows : []) {
      if (law && typeof law.id === 'string') byId.set(law.id, law);
    }
    return byId;
  } catch {
    return new Map();
  }
}

/** A read of one of the reference pages that did not come back. */
export class ReadError extends Error {
  constructor() {
    super('read failed');
  }
}

async function readJson<T>(path: string, signal?: AbortSignal): Promise<T> {
  let r: Response;
  try {
    r = await fetch(path, { headers: { Accept: 'application/json' }, signal });
  } catch (e) {
    if (isAbort(e)) throw e;
    throw new ReadError();
  }
  if (!r.ok) throw new ReadError();
  const data = (await r.json().catch(() => null)) as T | null;
  if (!data || typeof data !== 'object') throw new ReadError();
  return data;
}

/** Дүрэм: the traffic rules in full, chapter by chapter. */
export function rules(signal?: AbortSignal): Promise<RuleBook> {
  return readJson<RuleBook>('/api/rules', signal);
}

/** Торгууль: the fines of the traffic articles, part by part, with the backend's own amounts. */
export function fines(signal?: AbortSignal): Promise<FineBook> {
  return readJson<FineBook>('/api/fines', signal);
}
