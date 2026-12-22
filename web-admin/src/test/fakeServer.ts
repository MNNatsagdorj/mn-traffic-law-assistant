// A stand-in for the backend, at the fetch() level: the session, its CSRF
// token (rotated at sign-in, sign-out and expiry, refused when stale, as
// Spring Security does), the review endpoints and their history.
import type { HistoryEvent, QueueRow } from '../api/client';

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

export function fakeServer(account = { username: 'bat', displayName: 'Бат', role: 'official', password: 'pw' }) {
  const s = {
    signedIn: false,
    csrf: 'tok-anon',
    decided: new Set<number>(),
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
          stage: s.signedIn ? (account.role === 'official' ? 'legal' : 'qa') : null,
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
      if (method === 'POST' && headers['X-CSRF-TOKEN'] !== s.csrf) return json(403, { status: 403, error: 'Forbidden' });
      if (path === '/api/auth/login') {
        if (body?.username !== account.username || body?.password !== account.password) {
          return json(401, { message: 'Нэвтрэх нэр эсвэл нууц үг буруу байна.' });
        }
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
  return s;
}
