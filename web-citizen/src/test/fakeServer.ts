// A stand-in for the backend, at the fetch() level: the list of laws and the
// answer stream, which a test feeds event by event as ChatController would.
import type { Answer, FineBook, Hit, Law, RuleBook } from '../api/chat';

export const LAWS: Law[] = [
  { id: 'durem', nameMn: 'Замын хөдөлгөөний дүрэм', sourceUrl: 'https://legalinfo.mn/mn/detail?lawId=durem',
    fetchedAt: '2026-12-20T03:00:00.000+00:00' },
  { id: 'zorchil', nameMn: 'Зөрчлийн тухай', sourceUrl: 'https://legalinfo.mn/mn/detail?lawId=zorchil',
    // 00:30 on the 22nd in Ulaanbaatar.
    fetchedAt: '2026-12-21T16:30:00.000+00:00' },
  { id: 'zorchil_shalgan', nameMn: 'Зөрчил шалган шийдвэрлэх тухай', sourceUrl: 'javascript:alert(1)',
    fetchedAt: '2026-12-21T03:00:00.000+00:00' },
];

export const DISCLAIMER = 'Энэ үйлчилгээ нь албан ёсны үйлчилгээ биш бөгөөд хуулийн зөвлөгөө өгөхгүй.';

/** A full answer: every part of the contract the card can show. */
export const ANSWER: Answer = {
  situationSummary: 'Согтуугаар тээврийн хэрэгсэл жолоодсон нь зөрчил болно.',
  immediateSteps: ['Шийтгэлийн хуудсаа авч, огноог нь шалгана.', 'Торгуулиа хугацаанд нь төлнө.'],
  options: [
    { labelMn: 'Торгуулиа төлөх', descriptionMn: 'Шийтгэлийг хүлээн зөвшөөрч төлнө.', costMn: 'Торгуулийн дүн',
      deadlineId: null, citationChunkIds: ['zorchil:14.7:p7'] },
    { labelMn: 'Гомдол гаргах', descriptionMn: 'Шийтгэлийг эс зөвшөөрвөл гомдол гаргана.', costMn: null,
      deadlineId: 7, citationChunkIds: ['zorchil_shalgan:1.12:p2', 'zorchil_shalgan:1.12:p3'] },
  ],
  penalty: {
    unitsMin: 400, unitsMax: 400, mntMin: 400000, mntMax: 400000, licenceDeprived: true,
    licenceMonthsMin: 12, licenceMonthsMax: 12, detentionDaysMin: null, detentionDaysMax: null,
    subject: 'individual', verified: true,
  },
  deadlines: [
    { id: 7, kind: 'appeal', value: 5, unit: 'day', dayBasis: 'working',
      triggerEventMn: 'Шийтгэлийн хуудсыг гардан авсан өдрөөс', consequenceMn: 'Гомдол гаргах эрхээ алдана.',
      chunkId: 'zorchil_shalgan:1.12:p2' },
    { id: 8, kind: 'pay_fine', value: 15, unit: 'day', dayBasis: 'calendar', triggerEventMn: null,
      consequenceMn: null, chunkId: null },
  ],
  citations: [
    { chunkId: 'zorchil:14.7:p7', lawId: 'zorchil', article: '14.7', part: '9',
      quote: 'согтуурсан үедээ жолоодсон бол хүнийг дөрвөн зуун нэгжтэй тэнцэх хэмжээний төгрөгөөр торгож',
      whyRelevant: 'Согтуугаар жолоодсон тохиолдолд хамаарна.' },
    { chunkId: 'zorchil_shalgan:1.12:p2', lawId: 'zorchil_shalgan', article: '1.12', part: null, quote: null,
      whyRelevant: 'Гомдол гаргах хугацааг заасан.' },
  ],
  confidence: 'HIGH',
  escalation: 'Замын цагдаагийн хэлтэст хандана уу.',
  disclaimer: DISCLAIMER,
  reviewed: null,
  grounded: true,
};

/**
 * What the search with the question found: one provision ANSWER cites, one it
 * does not, with the chapter line the backend keeps for the search.
 */
export const HITS: Hit[] = [
  { chunkId: 'zorchil:14.7:p7', lawId: 'zorchil', article: '14.7', citation: '14 дүгээр зүйлийн 7–9 дахь хэсэг',
    text: '9.Согтуурсан үедээ тээврийн хэрэгсэл жолоодсон бол хүнийг дөрвөн зуун нэгжтэй тэнцэх хэмжээний төгрөгөөр торгоно.',
    lastAmendedYear: 2023 },
  { chunkId: 'durem:3.5:p3.5', lawId: 'durem', article: '3.5', citation: 'Замын хөдөлгөөний дүрмийн 3.5',
    text: 'Гурав. Жолоочийн үүрэг > 3.5\n3.5. Зам тээврийн осолд холбогдсон жолооч дараахь үүргийг хүлээнэ:\n'
      + 'а/ тээврийн хэрэгслээ нэн даруй зогсоож, ослын дохионы гэрлээ асаах;',
    lastAmendedYear: null },
];

/** What ChatService serves when it will not answer. */
export const REFUSAL: Answer = {
  situationSummary: 'Уучлаарай, энэ асуултад найдвартай хариулах хангалттай хууль зүйн үндэслэл олдсонгүй.',
  immediateSteps: [], options: [], penalty: null, deadlines: [], citations: [],
  confidence: 'INSUFFICIENT',
  escalation: 'Замын цагдаагийн байгууллагад шууд хандана уу.',
  disclaimer: DISCLAIMER,
  reviewed: null,
  grounded: false,
};

/** What /api/chat/reviewed serves: an answer staff wrote and an official approved. */
export const REVIEWED: Answer = {
  situationSummary: 'Согтуугаар жолоодсон бол жолоодох эрхийг нэг жилээр хасаж 400 нэгжээр торгоно.',
  immediateSteps: [], options: [], penalty: null, deadlines: [],
  citations: [
    { chunkId: 'zorchil:14.7:p7', lawId: 'zorchil', article: '14.7', part: null,
      quote: 'согтуурсан үедээ жолоодсон бол', whyRelevant: null },
  ],
  confidence: 'HIGH',
  escalation: null,
  disclaimer: DISCLAIMER,
  reviewed: { faqId: 12, question: 'Согтуугаар жолоодоод баригдвал ямар шийтгэл хүлээх вэ?',
    approvedAt: '2026-12-25T09:00:00+08:00' },
  grounded: true,
};

/** Two chapters of the rules, one clause stored as several lines of items. */
export const RULES: RuleBook = {
  lawId: 'durem',
  chapters: [
    { heading: 'Нэг. Нийтлэг үндэслэл', clauses: [
      { article: '1.1', text: '1.1. Энэ дүрмийн зорилго нь замын хөдөлгөөний нэгдсэн журам тогтооход оршино.' },
      { article: '1.2', text: '1.2. Энэ дүрэмд хэрэглэсэн дараахь нэр томьёог дор дурдсан утгаар ойлгоно:\n'
          + '1.2.1. “автобус” гэж зорчигч тээвэрлэх тээврийн хэрэгслийг;\n1.2.2. “гарц” гэж явган зорчигч гарах хэсгийг;' },
    ] },
    { heading: 'Арван хоёр. Тээврийн хэрэгслийн хурд', clauses: [
      { article: '12.1', text: '12.1. Суурин газарт цагт 60 км-ээс илүүгүй хурдтай явна.' },
    ] },
  ],
};

/** Two parts of 14.7, read as estimates: the gate is off. */
export const FINES: FineBook = {
  mntPerUnit: 1000,
  gated: false,
  articles: [{
    lawId: 'zorchil', article: '14.7',
    title: '14.7 дугаар зүйл. Замын хөдөлгөөний аюулгүй байдлын тухай хууль зөрчих',
    parts: [
      { part: '3', text: '3.Согтууруулах ундаа хэрэглэсэн үедээ:\n3.1.тээврийн хэрэгсэл жолоодсон бол жолоодох эрхийг хасч, '
          + 'хүнийг дөрвөн зуун нэгжтэй тэнцэх хэмжээний төгрөгөөр торгоно.',
        sanctions: [{ part: '3.1', subject: 'individual', units: 400, mnt: 400000, licenceDeprived: true,
          licenceMonthsMin: 12, licenceMonthsMax: 12, detentionDaysMin: null, detentionDaysMax: null,
          confiscation: false, verified: false }] },
      { part: '55', text: '55.Жолоодох эрхгүй этгээдээр тээврийн хэрэгсэл жолоодохыг шаардсан бол хүнийг хорин нэгжтэй, '
          + 'хуулийн этгээдийг хоёр зуун нэгжтэй тэнцэх хэмжээний төгрөгөөр торгоно.',
        sanctions: [
          { part: '55', subject: 'individual', units: 20, mnt: 20000, licenceDeprived: false, licenceMonthsMin: null,
            licenceMonthsMax: null, detentionDaysMin: null, detentionDaysMax: null, confiscation: false, verified: false },
          { part: '55', subject: 'legal_entity', units: 200, mnt: 200000, licenceDeprived: false, licenceMonthsMin: null,
            licenceMonthsMax: null, detentionDaysMin: null, detentionDaysMax: null, confiscation: false, verified: false },
        ] },
    ],
  }],
};

export interface Call {
  path: string;
  method: string;
  headers: Record<string, string>;
  body: Record<string, unknown> | null;
}

type Refusal = { status: number; body?: unknown; headers?: Record<string, string> } | 'network';

function abortError(): Error {
  return Object.assign(new Error('The operation was aborted.'), { name: 'AbortError' });
}

/**
 * One open answer stream. Nothing reaches the page until a test sends it, so
 * a test can look at the page between two events.
 */
export function openStream(signal?: AbortSignal | null) {
  const encoder = new TextEncoder();
  const queue: (Uint8Array | 'end' | 'drop')[] = [];
  let waiting: { resolve: (r: { done: boolean; value?: Uint8Array }) => void; reject: (e: unknown) => void } | null = null;
  const state = { cancelled: false, aborted: false };

  const pump = () => {
    if (!waiting || queue.length === 0) return;
    const reader = waiting;
    waiting = null;
    const item = queue.shift()!;
    if (item === 'end') reader.resolve({ done: true });
    else if (item === 'drop') reader.reject(new TypeError('network error'));
    else reader.resolve({ done: false, value: item });
  };
  signal?.addEventListener('abort', () => {
    state.aborted = true;
    const reader = waiting;
    waiting = null;
    reader?.reject(abortError());
  });

  const bytes = (chunk: Uint8Array) => { queue.push(chunk); pump(); };
  const raw = (text: string) => bytes(encoder.encode(text));
  const event = (name: string, data: unknown) => raw(`event:${name}\ndata:${JSON.stringify(data)}\n\n`);
  return {
    state,
    body: {
      getReader: () => ({
        read: () => new Promise<{ done: boolean; value?: Uint8Array }>((resolve, reject) => {
          if (signal?.aborted) return reject(abortError());
          waiting = { resolve, reject };
          pump();
        }),
        cancel: async () => { state.cancelled = true; },
      }),
    },
    bytes,
    raw,
    progress: (step: string) => event('progress', { step }),
    found: (hits: unknown[]) => event('found', { hits }),
    /** The answer's prose so far, as AnswerDraft.Draft. */
    draft: (draft: unknown) => event('draft', draft),
    /** The question of a reviewed answer near the one asked, as ChatController sends it. */
    offer: (offer: unknown) => event('offer', offer),
    answer: (answer: Answer) => event('answer', answer),
    error: (message: string) => event('error', { message }),
    /** The server closed the stream. */
    end: () => { queue.push('end'); pump(); },
    /** The connection was lost. */
    drop: () => { queue.push('drop'); pump(); },
  };
}

export type Stream = ReturnType<typeof openStream>;

export function fakeServer() {
  const s = {
    calls: [] as Call[],
    /** null: /api/laws answers 503. */
    laws: LAWS as Law[] | null,
    /** null: the read answers 503. */
    rules: RULES as RuleBook | null,
    fines: FINES as FineBook | null,
    /** How the next questions are refused, in order; when empty a question opens a stream. */
    refusals: [] as Refusal[],
    streams: [] as Stream[],
    /** How the next reviewed answers taken are refused, in order; when empty, REVIEWED. */
    takeRefusals: [] as Refusal[],
  };

  function json(status: number, body: unknown, headers: Record<string, string> = {}): Response {
    const text = JSON.stringify(body ?? null);
    return {
      ok: status >= 200 && status < 300,
      status,
      headers: new Headers(headers),
      body: null,
      json: async () => JSON.parse(text),
      text: async () => text,
    } as unknown as Response;
  }

  async function fetchFake(input: RequestInfo | URL, init: RequestInit = {}): Promise<Response> {
    const path = String(input);
    const method = (init.method ?? 'GET').toUpperCase();
    const headers: Record<string, string> = {};
    new Headers(init.headers).forEach((value, key) => { headers[key] = value; });
    s.calls.push({ path, method, headers, body: init.body ? JSON.parse(String(init.body)) : null });

    if (path === '/api/laws' && method === 'GET') {
      return s.laws ? json(200, s.laws) : json(503, { message: 'down' });
    }
    if (path === '/api/rules' && method === 'GET') {
      return s.rules ? json(200, s.rules) : json(503, { message: 'down' });
    }
    if (path === '/api/fines' && method === 'GET') {
      return s.fines ? json(200, s.fines) : json(503, { message: 'down' });
    }
    if (path === '/api/chat/stream' && method === 'POST') {
      if (init.signal?.aborted) throw abortError();
      const refusal = s.refusals.shift();
      if (refusal === 'network') throw new TypeError('Failed to fetch');
      if (refusal) return json(refusal.status, refusal.body, refusal.headers);
      const stream = openStream(init.signal);
      s.streams.push(stream);
      return {
        ok: true, status: 200, headers: new Headers({ 'Content-Type': 'text/event-stream' }), body: stream.body,
      } as unknown as Response;
    }
    if (path === '/api/chat/reviewed' && method === 'POST') {
      if (init.signal?.aborted) throw abortError();
      const refusal = s.takeRefusals.shift();
      if (refusal === 'network') throw new TypeError('Failed to fetch');
      if (refusal) return json(refusal.status, refusal.body, refusal.headers);
      return json(200, REVIEWED);
    }
    return json(404, { message: 'no such path' });
  }

  return {
    fetch: fetchFake as typeof fetch,
    state: s,
    /** The questions asked, in order. */
    questions: () => s.calls.filter(c => c.path === '/api/chat/stream'),
    /** The reviewed answers taken, in order. */
    taken: () => s.calls.filter(c => c.path === '/api/chat/reviewed'),
    /** The stream of the question asked last. */
    stream: () => s.streams.at(-1)!,
  };
}
