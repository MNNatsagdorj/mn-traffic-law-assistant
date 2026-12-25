// A stand-in for the backend, at the fetch() level: the session, its CSRF
// token (rotated after the password, at sign-in, sign-out and expiry, refused
// when stale, as Spring Security does), the two sign-in steps, the review
// endpoints and their history.
import type {
  Access, Account, AccountEvent, Faq, FaqEvent, FaqProvision, FaqView, HistoryEvent, QueueRow, QuestionRow,
} from '../api/client';

export const ROWS: QueueRow[] = [
  { kind: 'penalty', rowId: 1, lawId: 'zorchil', lawName: 'Зөрчлийн тухай', article: '14.7', part: '5.3',
    value: '400', valueUnit: 'нэгж', detail: 'unknown', headingPath: '14.7 дугаар зүйл. Тээврийн хэрэгсэл',
    rawExcerpt: 'дөрвөн зуун нэгжтэй', articleText: '5.3.согтуурсан\nбол хүнийг дөрвөн зуун\nнэгжтэй тэнцэх',
    sourceUrl: 'https://legalinfo.mn/x', qaDone: true, askedCount: 9 },
  { kind: 'deadline', rowId: 2, lawId: 'zorchil_shalgan', lawName: null, article: '1.12', part: '2', value: '5',
    valueUnit: 'day (ажлын)', detail: 'appeal', headingPath: '1.12 дугаар зүйл. Гомдол',
    rawExcerpt: 'ажлын 5 өдөр', articleText: '<img src=x onerror=alert(1)> ажлын 5 өдөр',
    sourceUrl: 'javascript:alert(1)', qaDone: true, askedCount: 4 },
  { kind: 'penalty', rowId: 3, lawId: 'durem', lawName: null, article: '12.2', part: null, value: '50',
    valueUnit: 'нэгж', detail: 'individual', headingPath: 'Арван хоёр. Хурд > 12.2', rawExcerpt: '',
    articleText: 'x', sourceUrl: null, qaDone: true, askedCount: 1 },
];

const ev = (e: Partial<HistoryEvent>): HistoryEvent => ({
  id: 0, at: null, kind: null, rowId: 0, event: null, source: 'desk', actor: null, actorName: null,
  lawId: null, lawName: null, article: null, part: null, value: null, reason: null, headingPath: null,
  textChanged: false, lost: false, ...e,
});

/** History of the provision of each queue row, by rowId, newest first. */
export const HIST: Record<number, HistoryEvent[]> = {
  2: [
    ev({ id: 9, at: '2026-12-22T06:00:00.000+00:00', kind: 'deadline', rowId: 2, event: 'qa_pass',
         actor: 'dev1', actorName: 'Хөгжүүлэгч', value: '5 day (ажлын) · appeal' }),
    ev({ id: 8, at: '2026-12-21T06:00:00.000+00:00', kind: 'deadline', rowId: 77, event: 'removed', source: 'load',
         actor: 'embed_load', actorName: 'embed_load', value: '7 day · appeal', lost: true }),
    ev({ id: 7, at: '2026-12-21T06:00:00.000+00:00', kind: 'deadline', rowId: 66, event: 'removed', source: 'load',
         actor: 'embed_load', actorName: 'embed_load', value: '6 day · appeal' }),
    ev({ id: 5, at: '2026-12-20T06:00:00.000+00:00', kind: 'deadline', rowId: 66, event: 'reject',
         actor: 'bat', actorName: 'Бат<script>', value: '6 day · appeal', reason: '<b>буруу</b>', textChanged: true }),
    ev({ id: 4, at: '2026-12-19T06:00:00.000+00:00', kind: 'deadline', rowId: 66, event: 'approve', source: 'db',
         actor: 'postgres', actorName: 'postgres', value: '6 day · appeal' }),
  ],
};

/** The recent-events list: 60 events, newest first; every third is bat's. */
export const LOG: HistoryEvent[] = Array.from({ length: 60 }, (_, k) => ev({
  id: 160 - k, at: '2026-12-22T05:00:00.000+00:00', kind: k % 2 ? 'deadline' : 'penalty', rowId: 1,
  event: 'qa_pass', actor: k % 3 ? 'dev1' : 'bat', actorName: k % 3 ? 'Хөгжүүлэгч' : 'Бат',
  lawId: 'zorchil', lawName: 'Зөрчлийн тухай', article: '14.7', part: '5.3',
  headingPath: '14.7 дугаар зүйл. Тээврийн хэрэгсэл', value: '400 нэгж · unknown',
}));

export interface Call {
  path: string;
  method: string;
  headers: Record<string, string>;
  body: Record<string, unknown> | null;
}

type Reply = { status: number; body?: unknown } | 'network';

/** The code the account's authenticator app shows in these tests. */
export const CODE = '123456';
export const SECRET = 'JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP';
export const WRONG_CODE = 'Код буруу байна. Аппын одоо харуулж буй 6 оронтой кодыг оруулна уу.';
export const START_AGAIN = 'Нэвтрэх хугацаа дууссан. Нэвтрэх нэр, нууц үгээ дахин оруулна уу.';

type FakeAccount = { username: string; displayName: string; role: string; password: string; enrolled?: boolean };

export function fakeServer(account: FakeAccount = { username: 'bat', displayName: 'Бат', role: 'official', password: 'pw' }) {
  const s = {
    signedIn: false,
    /** the password was right and the code has not come yet */
    pending: false,
    /** false: the account has no second factor yet, and sets one up at sign-in */
    enrolled: account.enrolled ?? true,
    csrf: 'tok-anon',
    decided: new Set<number>(),
    /** the super-admin's data: accounts, their history, questions, readings */
    admin: adminData(),
    /** the frequent questions' answers and their history, by answer id */
    faqs: faqData(),
    faqEvents: {} as Record<number, FaqEvent[]>,
    calls: [] as Call[],
    /** replies for the next review POSTs, before any other check */
    replies: [] as Reply[],
    /** the first provision-history request for this row answers only on release() */
    holdRow: null as number | null,
    release: null as null | (() => void),
    /** the session ends server-side: the next request finds no session */
    expire() {
      s.signedIn = false;
      s.csrf = 'tok-expired';
    },
    posts: () => s.calls.filter(c => c.method === 'POST'),
    gets: (prefix: string) => s.calls.filter(c => c.method === 'GET' && c.path.startsWith(prefix)),
    fetch: async (path: string, init: RequestInit = {}): Promise<Response> => {
      const method = init.method ?? 'GET';
      const headers = (init.headers ?? {}) as Record<string, string>;
      const body = init.body ? JSON.parse(String(init.body)) : null;
      s.calls.push({ path, method, headers, body });
      const json = (status: number, data?: unknown) =>
        ({ ok: status < 300, status, json: async () => data ?? null }) as unknown as Response;

      if (path === '/api/auth/me') {
        return json(200, {
          authenticated: s.signedIn,
          username: s.signedIn ? account.username : null,
          displayName: s.signedIn ? account.displayName : null,
          role: s.signedIn ? account.role : null,
          stage: s.signedIn && account.role !== 'superadmin' ? (account.role === 'official' ? 'legal' : 'qa') : null,
          csrfHeader: 'X-CSRF-TOKEN',
          csrfToken: s.csrf,
        });
      }
      const review = path.startsWith('/api/review/');
      if (method === 'POST' && review && s.replies.length) {
        const r = s.replies.shift()!;
        if (r === 'network') throw new TypeError('Failed to fetch');
        return json(r.status, r.body);
      }
      // CsrfFilter runs before the authorization check.
      if (method !== 'GET' && headers['X-CSRF-TOKEN'] !== s.csrf) return json(403, { status: 403, error: 'Forbidden' });
      if (path === '/api/auth/login') {
        if (body?.username !== account.username || body?.password !== account.password) {
          return json(401, { message: 'Нэвтрэх нэр эсвэл нууц үг буруу байна.' });
        }
        s.signedIn = false;
        s.pending = true;
        s.csrf = 'tok-pw';
        return json(200, s.enrolled
          ? { next: 'code', secret: null, otpauthUri: null }
          : { next: 'setup', secret: SECRET,
              otpauthUri: `otpauth://totp/Test:${account.username}?secret=${SECRET}&issuer=Test` });
      }
      if (path === '/api/auth/second-factor') {
        if (!s.pending) return json(409, { message: START_AGAIN });
        if (String(body?.code ?? '').replace(/\s/g, '') !== CODE) return json(401, { message: WRONG_CODE });
        s.pending = false;
        s.enrolled = true;
        s.signedIn = true;
        s.csrf = 'tok-1';
        return json(204);
      }
      if (path === '/api/auth/logout') {
        s.signedIn = false;
        s.csrf = 'tok-out';
        return json(204);
      }
      if (review && !s.signedIn) return json(401);
      if (path === '/api/auth/password') {
        if (!s.signedIn) return json(401);
        if (body?.current !== account.password) return json(400, { message: 'Одоогийн нууц үг буруу байна.' });
        if (String(body?.next ?? '').length < 12) return json(400, { message: 'Нууц үг дор хаяж 12 тэмдэгт байна.' });
        account.password = String(body?.next);
        return json(204);
      }
      if (path.startsWith('/api/admin/')) {
        if (!s.signedIn) return json(401);
        if (account.role !== 'superadmin') return json(403);
        return admin(path, method, body, json);
      }

      if (path.startsWith('/api/review/faq')) return faq(path, method, body, json);
      const q = new URLSearchParams(path.split('?')[1] ?? '');
      if (path.startsWith('/api/review/queue')) {
        return json(200, ROWS.filter(r => !s.decided.has(r.rowId) && (!q.get('kind') || r.kind === q.get('kind'))));
      }
      if (path === '/api/review/progress') {
        return json(200, [
          { kind: 'deadline', signedOff: 10, rejected: 1, readyForOfficial: 4, needsQa: 7 },
          { kind: 'penalty', signedOff: 20, rejected: 2, readyForOfficial: 6, needsQa: 5 },
        ]);
      }
      if (path.startsWith('/api/review/history/provision?')) {
        const id = Number(q.get('rowId'));
        if (id === s.holdRow) {
          s.holdRow = null;
          return new Promise(res => {
            s.release = () => res(json(200, [{ ...HIST[2][0], rowId: 1, actorName: 'STALE' }]));
          });
        }
        return json(200, HIST[id] ?? []);
      }
      if (path.startsWith('/api/review/history?')) {
        const before = Number(q.get('before') ?? Infinity);
        return json(200, LOG.filter(e => e.id < before
                                       && (!q.get('kind') || e.kind === q.get('kind'))
                                       && (!q.get('mine') || e.actor === account.username))
                            .slice(0, Number(q.get('limit'))));
      }
      if (path === '/api/review/decide') {
        s.decided.add(Number(body?.rowId));
        return json(204);
      }
      if (path === '/api/review/undo') {
        s.decided.delete(Number(body?.rowId));
        return json(204);
      }
      return json(404);
    },
  };
  type Json = (status: number, data?: unknown) => Response;

  /** FaqController's rules, as far as the desk can meet them. */
  function faq(path: string, method: string, body: Record<string, unknown> | null, json: Json): Response {
    const route = path.split('?')[0];
    const q = new URLSearchParams(path.split('?')[1] ?? '').get('q') ?? '';
    const official = account.role === 'official';
    const log = (f: Faq, event: string) => {
      (s.faqEvents[f.id] ??= []).unshift({ id: Object.values(s.faqEvents).flat().length + 1, at: stamp(), faqId: f.id,
        event, source: 'desk', actor: account.username, actorName: account.displayName, question: f.question,
        wordings: f.wordings, answer: f.answer, chunkIds: f.chunkIds, status: f.status });
    };
    if (route === '/api/review/faq' && method === 'GET') return json(200, s.faqs);
    if (route === '/api/review/faq/provisions') return json(200, q === 'none' ? [] : PROVISIONS);
    if (route === '/api/review/faq/match') {
      // As FaqService.weighed, with only the first answer the chat may serve counting.
      const near = (v: FaqView, similarity: number, codesAgree: boolean) => ({
        faq: v, wording: v.faq!.question, similarity, codesAgree,
        wouldServe: codesAgree && v.faq!.served && similarity >= 0.93,
        wouldOffer: codesAgree && v.faq!.served && similarity >= 0.75 && similarity < 0.93 });
      const approved = s.faqs.find(v => v.faq!.served)!;
      const draft = s.faqs.find(v => v.faq!.status === 'draft')!;
      const b = !/^C /.test(q);
      // A question that starts "Ойр": near the approved answer, not near enough to serve.
      const similarity = /^Ойр /.test(q) ? 0.85 : 0.95;
      return json(200, { searchedAs: q.replace(/^b /, 'Б '), minSimilarity: 0.93, offerSimilarity: 0.75,
                         nearest: [near(approved, similarity, b), near(draft, 0.81, true)] });
    }
    if (route === '/api/review/faq' && method === 'POST') {
      const f: Faq = { ...FAQ_BASE, id: 100 + s.faqs.length, question: String(body?.question),
        wordings: (body?.wordings as string[]) ?? [], answer: String(body?.answer),
        chunkIds: (body?.chunkIds as string[]) ?? [], writtenBy: account.username,
        writtenByName: account.displayName, writtenAt: stamp() };
      const v = { faq: f, provisions: PROVISIONS.filter(p => f.chunkIds!.includes(p.chunkId!)) };
      s.faqs.unshift(v);
      log(f, 'written');
      return json(201, v);
    }
    const m = route.match(/^\/api\/review\/faq\/(\d+)(?:\/(approve|reopen|retire|history))?$/);
    const v = m && s.faqs.find(x => x.faq!.id === Number(m[1]));
    if (!m || !v) return json(404, { message: 'Хариулт олдсонгүй.' });
    const f = v.faq!;
    const stale = () => json(409, { message: FAQ_STALE });
    if (m[2] === 'history') return json(200, s.faqEvents[f.id] ?? []);
    if (!m[2] && method === 'PUT') {
      if (body?.writtenAt !== f.writtenAt) return stale();
      Object.assign(f, { question: String(body?.question), wordings: body?.wordings, answer: String(body?.answer),
        chunkIds: body?.chunkIds, status: 'draft', writtenBy: account.username, writtenByName: account.displayName,
        writtenAt: stamp(), approvedBy: null, approvedByName: null, approvedAt: null, served: false });
      v.provisions = PROVISIONS.filter(p => f.chunkIds!.includes(p.chunkId!));
      log(f, 'edited');
      return json(200, v);
    }
    if (m[2] === 'approve') {
      if (!official) return json(403, { message: 'Хариултыг зөвхөн албан тушаалтан баталж, цуцална.' });
      if (f.writtenBy === account.username) return json(409, { message: FAQ_OWN });
      if (f.status !== 'draft' || body?.writtenAt !== f.writtenAt) return stale();
      Object.assign(f, { status: 'approved', approvedBy: account.username, approvedByName: account.displayName,
        approvedAt: stamp(), served: true });
      log(f, 'approved');
      return json(200, v);
    }
    if (m[2] === 'reopen') {
      if (f.status !== 'approved') return stale();
      Object.assign(f, { status: 'draft', approvedBy: null, approvedByName: null, approvedAt: null, served: false });
      log(f, 'reopened');
      return json(200, v);
    }
    if (m[2] === 'retire') {
      if (!official) return json(403, { message: 'Хариултыг зөвхөн албан тушаалтан баталж, цуцална.' });
      if (f.status === 'retired') return stale();
      Object.assign(f, { status: 'retired', retiredBy: account.username, retiredByName: account.displayName,
        retiredAt: stamp(), served: false });
      log(f, 'retired');
      return json(200, v);
    }
    return json(404);
  }

  function admin(path: string, method: string, body: Record<string, unknown> | null, json: Json): Response {
    const a = s.admin;
    const q = new URLSearchParams(path.split('?')[1] ?? '');
    const route = path.split('?')[0];
    const log = (username: string, event: string, detail: Record<string, string> = {}) =>
      a.events.unshift({ id: a.events.length + 1, at: '2026-12-22T08:00:00.000+00:00', username, event, source: 'admin',
                         actor: account.username, actorName: account.displayName, detail });
    const find = (u: string) => a.accounts.find(x => x.username === decodeURIComponent(u));

    if (route === '/api/admin/accounts' && method === 'GET') return json(200, a.accounts);
    if (route === '/api/admin/accounts' && method === 'POST') {
      if (find(String(body?.username))) return json(409, { message: 'Энэ нэвтрэх нэр бүртгэлтэй байна.' });
      const created: Account = { username: String(body?.username), displayName: String(body?.displayName),
                                 role: String(body?.role), createdAt: '2026-12-22T08:00:00.000+00:00', disabledAt: null,
                                 secondFactorSince: null };
      a.accounts.push(created);
      log(created.username!, 'created', { role: created.role!, display_name: created.displayName! });
      return json(201, created);
    }
    if (route === '/api/admin/accounts/events') {
      const before = Number(q.get('before') ?? Infinity);
      return json(200, a.events.filter(e => e.id < before && (!q.get('username') || e.username === q.get('username')))
                                .slice(0, Number(q.get('limit'))));
    }
    const m = route.match(/^\/api\/admin\/accounts\/([^/]+)(?:\/(password|disable|enable|second-factor\/reset))?$/);
    if (m) {
      const target = find(m[1]);
      if (!target) return json(404, { message: 'Ийм бүртгэл олдсонгүй.' });
      if (!m[2] && method === 'PATCH') {
        if (body?.displayName) { log(target.username!, 'renamed'); target.displayName = String(body.displayName); }
        if (body?.role) { log(target.username!, 'role_changed'); target.role = String(body.role); }
        return json(200, target);
      }
      if (m[2] === 'password') { log(target.username!, 'password_changed'); return json(204); }
      if (m[2] === 'disable') { target.disabledAt = '2026-12-22T08:00:00.000+00:00'; log(target.username!, 'disabled'); }
      if (m[2] === 'enable') { target.disabledAt = null; log(target.username!, 'enabled'); }
      if (m[2] === 'second-factor/reset') { target.secondFactorSince = null; log(target.username!, 'second_factor_reset'); }
      return json(200, target);
    }
    if (route === '/api/admin/questions' && method === 'GET') {
      return json(200, a.questions.filter(x => !q.get('ungroundedOnly') || !x.grounded));
    }
    if (route === '/api/admin/questions/access') return json(200, a.access);
    const r = route.match(/^\/api\/admin\/questions\/(\d+)\/reveal$/);
    if (r && method === 'POST') {
      const id = Number(r[1]);
      const reason = String(body?.reason ?? '').trim();
      if (reason.length < 10) return json(400, { message: 'Үзэх шалтгаанаа 10–1000 тэмдэгтээр бичнэ үү.' });
      const access: Access = { id: a.access.length + 1, at: '2026-12-22T08:00:00.000+00:00', actor: account.username,
                               actorName: account.displayName, qaLogId: id, reason };
      a.access.unshift(access);
      return json(200, { id, question: QUESTIONS_TEXT[id], accessId: access.id, answer: {
        situationSummary: 'Согтуугаар жолоодсон.', immediateSteps: ['Зогсоо.'], options: [], penalty: null, deadlines: [],
        citations: [{ chunkId: 'zorchil:14.7', lawId: 'zorchil', article: '14.7', quote: '', whyRelevant: 'Согтуу' }],
        confidence: 'MEDIUM', escalation: null, disclaimer: '' } });
    }
    return json(404);
  }

  return s;
}

export const FAQ_STALE = 'Энэ хариултыг өөр хэн нэгэн өөрчилсөн эсвэл төлөв нь өөрчлөгдсөн байна.';
export const FAQ_OWN = 'Өөрийн бичсэн эсвэл сүүлд засварласан хариултыг өөрөө батлах боломжгүй.';

let stamps = 0;
/** A later time at each call: an edit's version changes, as written_at does. */
const stamp = () => `2026-12-24T02:00:${String(++stamps % 60).padStart(2, '0')}.${String(stamps).padStart(3, '0')}+00:00`;

export const PROVISIONS: FaqProvision[] = [
  { chunkId: 'durem:2.1', lawId: 'durem', citation: 'Замын хөдөлгөөний дүрмийн 2.1', inForce: true,
    text: '2.1. Тээврийн хэрэгслийг дараах ангилалд хуваана: “B” ангилал — суудлын автомашин…' },
  { chunkId: 'zorchil:14.7:p5', lawId: 'zorchil', citation: '14.7 дугаар зүйлийн 5 дахь хэсэг', inForce: true,
    text: '5.Согтууруулах ундаа хэрэглэсэн жолоочийг…' },
];

const FAQ_BASE: Faq = {
  id: 0, question: '', wordings: [], answer: '', chunkIds: ['durem:2.1'], status: 'draft',
  writtenBy: 'dev1', writtenByName: 'Хөгжүүлэгч', writtenAt: '2026-12-23T01:00:00.000+00:00',
  approvedBy: null, approvedByName: null, approvedAt: null, retiredBy: null, retiredByName: null, retiredAt: null,
  inForce: true, served: false,
};

/** A draft by dev1, one served, and one approved before the law it cites changed. */
function faqData(): FaqView[] {
  const view = (f: Partial<Faq>): FaqView => {
    const faq = { ...FAQ_BASE, ...f };
    return { faq, provisions: PROVISIONS.filter(p => faq.chunkIds!.includes(p.chunkId!)) };
  };
  return [
    view({ id: 1, question: 'Б ангиллын үнэмлэхээр ямар машин жолоодох вэ?',
           answer: 'Б ангиллаар суудлын автомашин жолоодно.' }),
    view({ id: 2, question: 'Согтуу жолоодвол ямар шийтгэлтэй вэ?', wordings: ['Архи уугаад машин барьвал?'],
           answer: 'Жолоодох эрхийг хасч, торгоно.', chunkIds: ['zorchil:14.7:p5'], status: 'approved',
           approvedBy: 'off2', approvedByName: 'Оюун', approvedAt: '2026-12-23T03:00:00.000+00:00', served: true }),
    view({ id: 3, question: 'Үнэмлэх хэдэн жил хүчинтэй вэ?', answer: 'Арван жил.', status: 'approved',
           approvedBy: 'off2', approvedByName: 'Оюун', approvedAt: '2026-12-23T03:00:00.000+00:00', served: false }),
  ];
}

export const QUESTIONS_TEXT: Record<number, string> = {
  12: 'УБА-1234 дугаартай машин мөргөсөн, торгууль хэд вэ?',
  11: 'Хурд хэтрүүлбэл?',
};

function adminData() {
  const account = (username: string, displayName: string, role: string, disabledAt: string | null = null): Account =>
    ({ username, displayName, role, createdAt: '2026-12-01T00:00:00.000+00:00', disabledAt,
       secondFactorSince: username === 'dev1' ? null : '2026-12-02T00:00:00.000+00:00' });
  const question = (id: number, grounded: boolean): QuestionRow => ({
    id, askedAt: '2026-12-22T07:00:00.000+00:00', model: 'Qwen3-4B', grounded, refused: !grounded,
    confidence: grounded ? 'MEDIUM' : 'INSUFFICIENT', latencyMs: 8400, retrievedIds: ['zorchil:14.7'],
    citedIds: grounded ? ['zorchil:14.7'] : [], feedback: null, keyId: 'k1', reads: 0,
    refusalReason: grounded ? null : 'citation to a chunk no tool returned: zorchil:14.8',
  });
  return {
    accounts: [
      account('boldoo', 'Болдбаатар', 'superadmin'),
      account('sa2', 'Сараа', 'superadmin'),
      account('bat', 'Бат', 'official'),
      account('dev1', 'Хөгжүүлэгч', 'qa'),
      account('old', 'Хуучин', 'qa', '2026-12-10T00:00:00.000+00:00'),
    ],
    events: [] as AccountEvent[],
    questions: [question(12, true), question(11, false)],
    access: [] as Access[],
  };
}
