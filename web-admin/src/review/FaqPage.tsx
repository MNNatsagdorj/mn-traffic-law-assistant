// Answers to frequent questions (011_faq.sql, FaqController). A qa or official
// account writes one; an official who did not write it approves it; the chat
// then serves it, in place of the model's answer, to a question close enough
// to its question or to one of its other wordings, and offers its question to
// one that is only near, for the citizen to choose. An edit makes it a draft
// again, and an answer whose provisions changed since it was approved is not
// served until it is approved again. The tester shows what a question would
// meet, before a citizen asks it.
import { useCallback, useEffect, useState, type FormEvent, type KeyboardEvent } from 'react';
import * as api from '../api/client';
import { Alert, BUTTON } from '../admin/AdminLayout';
import { useAuth } from '../auth/AuthProvider';
import { when } from '../lib/events';
import { Dialog, Field, FIELD } from '../ui/Dialog';

const AREA = 'w-full bg-surface border border-field rounded-lg px-3 py-2 text-[14px] leading-[1.5]';
const PRIMARY = 'h-8 px-3 rounded-lg bg-primary text-white text-[12.5px] font-semibold hover:opacity-90 disabled:opacity-50 press';
const MAX_PROVISIONS = 8;

type Tone = 'qa' | 'approve' | 'reject' | 'muted';

/** What the desk says of an answer's state, and what to do about it. */
export function stateOf(f: api.Faq): { label: string; tone: Tone; note: string | null } {
  if (f.status === 'draft') {
    return { label: 'Ноорог', tone: 'qa',
             note: f.inForce ? null : 'Иш татсан заалт хүчингүй болсон: заалтыг солиж засна уу.' };
  }
  if (f.status === 'approved') {
    if (f.served) return { label: 'Батлагдсан · иргэдэд өгч байна', tone: 'approve', note: null };
    return { label: 'Батлагдсан · өгөхгүй байна', tone: 'reject',
             note: f.inForce
               ? 'Батласнаас хойш иш татсан заалтын бичвэр өөрчлөгдсөн. Хариултаа шалгаад «Ноорог болгох»-оор дахин батлуулна уу.'
               : 'Иш татсан заалт хүчингүй болсон: заалтыг солиж засна уу.' };
  }
  return { label: 'Цуцалсан', tone: 'muted', note: null };
}

const TONE: Record<Tone, string> = {
  qa: 'text-qa border-qa/40',
  approve: 'text-approve border-approve/40',
  reject: 'text-reject border-reject/40',
  muted: 'text-muted border-line',
};

export const FAQ_EVENT: Record<string, string> = {
  written: 'Бичсэн',
  edited: 'Зассан',
  approved: 'Баталсан',
  reopened: 'Ноорог болгосон',
  retired: 'Цуцалсан',
  deleted: 'Өгөгдлийн сангаас устгасан',
};

/**
 * Why a near answer would be neither served nor offered for the question
 * tested; or which. Offered below {@code min}: the citizen is shown its
 * question, and gets its answer by choosing it.
 */
export function verdict(n: api.Near, offerMin: number): string {
  const f = n.faq?.faq;
  if (n.wouldServe) return 'Энэ хариултыг өгнө';
  if (n.wouldOffer) return 'Асуултыг нь иргэнд санал болгоно';
  if (!f || f.status !== 'approved') return 'Батлагдаагүй';
  if (!f.served) return 'Хуулийн заалт өөрчлөгдсөн';
  if (!n.codesAgree) return 'Ангилал эсвэл тоо таарахгүй';
  if (n.similarity < offerMin) return `Хангалттай ойр биш (${offerMin.toFixed(2)}-оос бага)`;
  return 'Илүү ойр хариулт сонгогдоно';
}

type Open =
  | { kind: 'write' }
  | { kind: 'edit'; view: api.FaqView }
  | { kind: 'approve'; view: api.FaqView }
  | { kind: 'retire'; view: api.FaqView }
  | null;

export function FaqPage() {
  const { me } = useAuth();
  const official = me?.role === 'official';
  const [list, setList] = useState<api.FaqView[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [open, setOpen] = useState<Open>(null);

  const load = useCallback(async () => {
    try {
      setList((await api.faqs()).filter(v => v.faq));
      setError(null);
    } catch (e) {
      setError(api.messageOf(e));
    }
  }, []);
  useEffect(() => { void load(); }, [load]);

  const done = (message: string) => {
    setOpen(null);
    setNotice(message);
    void load();
  };

  const reopen = async (v: api.FaqView) => {
    setNotice(null);
    try {
      await api.reopenFaq(v.faq!.id);
      done('Ноорог боллоо. Албан тушаалтан дахин батална.');
    } catch (e) {
      setError(api.messageOf(e));
      void load();
    }
  };

  return (
    <div className="flex-1 overflow-y-auto">
      <Alert>{error}</Alert>
      <section aria-label="Түгээмэл асуулт" className="max-w-[110ch] mx-auto p-4 sm:p-6">
        <div className="flex items-center gap-3 mb-2">
          <h2 className="text-[13px] font-semibold text-muted m-0">Түгээмэл асуултын хариулт</h2>
          <button type="button" className={'ml-auto ' + PRIMARY}
                  onClick={() => { setNotice(null); setOpen({ kind: 'write' }); }}>
            Шинэ хариулт
          </button>
        </div>
        <p className="m-0 mb-4 text-[13px] text-muted leading-relaxed max-w-[80ch]">
          Энд бичсэн хариултыг бичээгүй өөр албан тушаалтан баталсны дараа иргэний асуулт түүнтэй хангалттай ойр
          байвал чат загварын оронд шууд, «Хянагдсан хариулт» гэж өгнө. Засвар бүр хариултыг дахин ноорог болгоно.
        </p>
        {notice && <p role="status" className="m-0 mb-3 text-[13px] text-approve">{notice}</p>}
        <MatchTester />
        {list && list.length > 0 && (
          <ul aria-label="Хариултууд" className="list-none m-0 p-0 flex flex-col gap-3">
            {list.map(v => (
              <FaqCard key={v.faq!.id} view={v} me={me?.username ?? null} official={official}
                       onEdit={() => { setNotice(null); setOpen({ kind: 'edit', view: v }); }}
                       onApprove={() => { setNotice(null); setOpen({ kind: 'approve', view: v }); }}
                       onRetire={() => { setNotice(null); setOpen({ kind: 'retire', view: v }); }}
                       onReopen={() => void reopen(v)} />
            ))}
          </ul>
        )}
        {list?.length === 0 && (
          <p className="text-muted text-[14px] m-0">Хариулт алга. Иргэд хамгийн их асуудаг асуултаас эхэлнэ үү.</p>
        )}
        {!list && !error && <p className="text-muted text-[14px] m-0">Ачаалж байна…</p>}
      </section>

      {open?.kind === 'write' && <TextDialog view={null} onDone={done} onCancel={() => setOpen(null)} />}
      {open?.kind === 'edit' && <TextDialog view={open.view} onDone={done} onCancel={() => setOpen(null)} />}
      {open?.kind === 'approve' && <ApproveDialog view={open.view} onDone={done} onCancel={() => setOpen(null)} />}
      {open?.kind === 'retire' && <RetireDialog view={open.view} onDone={done} onCancel={() => setOpen(null)} />}
    </div>
  );
}

function FaqCard({ view, me, official, onEdit, onApprove, onRetire, onReopen }: {
  view: api.FaqView;
  me: string | null;
  official: boolean;
  onEdit(): void;
  onApprove(): void;
  onRetire(): void;
  onReopen(): void;
}) {
  const f = view.faq!;
  const s = stateOf(f);
  const own = f.writtenBy === me;
  const [events, setEvents] = useState<api.FaqEvent[] | null>(null);
  const [eventsError, setEventsError] = useState<string | null>(null);
  const [showEvents, setShowEvents] = useState(false);

  const toggleEvents = async () => {
    if (showEvents) { setShowEvents(false); return; }
    setShowEvents(true);
    setEventsError(null);
    try {
      setEvents(await api.faqHistory(f.id));
    } catch (e) {
      setEventsError(api.messageOf(e));
    }
  };

  return (
    <li data-testid="faq" aria-label={f.question ?? ''} className="bg-card border border-line rounded-card p-4">
      <div className="flex flex-wrap items-start gap-x-3 gap-y-1.5">
        <h3 className="m-0 flex-1 min-w-[20ch] text-[15px] font-semibold leading-snug break-words">{f.question}</h3>
        <span data-testid="faq-state"
              className={'shrink-0 px-2 py-0.5 rounded-full border text-[12px] font-medium ' + TONE[s.tone]}>
          {s.label}
        </span>
      </div>
      {(f.wordings?.length ?? 0) > 0 && (
        <p className="m-0 mt-1 text-[12.5px] text-muted break-words">
          Өөр хэлбэрээр: {f.wordings!.join(' · ')}
        </p>
      )}
      <p className="m-0 mt-2.5 text-[14px] leading-[1.55] whitespace-pre-line break-words">{f.answer}</p>
      <ul aria-label="Иш татсан заалт" className="list-none m-0 mt-2.5 p-0 flex flex-col gap-1 text-[13px]">
        {(view.provisions ?? []).map(p => (
          <li key={p.chunkId} className={p.inForce ? '' : 'text-reject'}>
            {p.inForce ? p.citation : `${p.chunkId} — хүчингүй`}
            <span className="text-muted"> · {p.lawId}</span>
          </li>
        ))}
      </ul>
      {s.note && <p className="m-0 mt-2.5 text-[13px] text-reject">{s.note}</p>}
      <p className="m-0 mt-2.5 text-[12.5px] text-muted">
        Бичсэн: {f.writtenByName || f.writtenBy}, {when(f.writtenAt)}
        {f.approvedAt && <> · Баталсан: {f.approvedByName || f.approvedBy}, {when(f.approvedAt)}</>}
        {f.retiredAt && <> · Цуцалсан: {f.retiredByName || f.retiredBy}, {when(f.retiredAt)}</>}
      </p>
      <div className="mt-3 flex flex-wrap items-center gap-1.5">
        <button type="button" className={BUTTON} onClick={onEdit}>Засах</button>
        {official && f.status === 'draft' && !own && f.inForce && (
          <button type="button" className={PRIMARY} onClick={onApprove}>Батлах</button>
        )}
        {f.status === 'approved' && <button type="button" className={BUTTON} onClick={onReopen}>Ноорог болгох</button>}
        {official && f.status !== 'retired' && (
          <button type="button" className={BUTTON + ' text-reject'} onClick={onRetire}>Цуцлах</button>
        )}
        <button type="button" className={BUTTON} aria-expanded={showEvents} onClick={() => void toggleEvents()}>
          Түүх
        </button>
        {f.status === 'draft' && (
          <span className="text-[12.5px] text-muted">
            {official && own
              ? 'Өөрийн бичсэн эсвэл сүүлд зассан хариултыг өөр албан тушаалтан батална.'
              : official ? '' : 'Албан тушаалтан батлахыг хүлээж байна.'}
          </span>
        )}
      </div>
      {showEvents && (
        <div className="mt-3 border-t border-line pt-2">
          {eventsError
            ? <p role="alert" className="m-0 text-[13px] text-reject">{eventsError}</p>
            : events ? <FaqEvents events={events} /> : <p className="m-0 text-[13px] text-muted">Ачаалж байна…</p>}
        </div>
      )}
    </li>
  );
}

function FaqEvents({ events }: { events: api.FaqEvent[] }) {
  if (!events.length) return <p className="m-0 text-[13px] text-muted">Бичлэг байхгүй байна.</p>;
  return (
    <ol aria-label="Хариултын түүх" className="list-none m-0 p-0 text-[13px]">
      {events.map(e => (
        <li key={e.id} className="py-1.5 border-b border-line last:border-b-0">
          <time className="text-muted tabular mr-2 whitespace-nowrap">{when(e.at)}</time>
          <span className={'font-semibold ' + (e.source === 'db' ? 'text-reject' : '')}>
            {FAQ_EVENT[e.event ?? ''] ?? e.event}
          </span>
          {' · '}{e.actorName || e.actor}{e.source === 'db' ? ' — өгөгдлийн сангаас шууд' : ''}
          {(e.event === 'written' || e.event === 'edited') && (
            <p className="m-0 mt-0.5 text-muted break-words whitespace-pre-line">{e.answer}</p>
          )}
        </li>
      ))}
    </ol>
  );
}

/** What a question would meet: the nearest answers, and whether the chat would serve one. */
function MatchTester() {
  const [q, setQ] = useState('');
  const [result, setResult] = useState<{ asked: string; test: api.MatchTest } | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const test = async (e: FormEvent) => {
    e.preventDefault();
    const asked = q.trim();
    if (!asked) return;
    setBusy(true);
    setError(null);
    try {
      setResult({ asked, test: await api.faqMatch(asked) });
    } catch (err) {
      setResult(null);
      setError(api.messageOf(err));
    } finally {
      setBusy(false);
    }
  };

  const nearest = result?.test.nearest ?? [];
  const served = nearest.find(n => n.wouldServe);
  const offered = nearest.find(n => n.wouldOffer);
  return (
    <section aria-label="Асуулт турших" className="bg-card border border-line rounded-card p-4 mb-4">
      <form onSubmit={e => void test(e)} className="flex gap-2">
        <label htmlFor="faq-test" className="sr-only">Туршиж үзэх асуулт</label>
        <input id="faq-test" className={FIELD} value={q} onChange={e => setQ(e.target.value)}
               placeholder="Иргэн хэрхэн асуухыг бичиж туршина уу" />
        <button type="submit" disabled={busy} className={BUTTON + ' h-10 shrink-0'}>Турших</button>
      </form>
      {error && <p role="alert" className="m-0 mt-2 text-[13px] text-reject">{error}</p>}
      {result && (
        <div data-testid="match" className="mt-3 text-[13px]">
          <p className="m-0 font-semibold">
            {served
              ? `Загварын оронд «${served.faq?.faq?.question}» хариултыг шууд өгнө.`
              : offered
                ? `«${offered.faq?.faq?.question}» асуултыг иргэнд санал болгоно: сонговол түүний хариултыг өгч, `
                  + 'сонгохгүй бол загвар хариулна.'
                : 'Түгээмэл хариулт өгөхгүй: энэ асуултад загвар хариулна.'}
          </p>
          {result.test.searchedAs && result.test.searchedAs !== result.asked && (
            <p className="m-0 mt-1 text-muted">Хайсан хэлбэр: {result.test.searchedAs}</p>
          )}
          {nearest.length > 0 && (
            <ol aria-label="Ойролцоо хариултууд" className="list-none m-0 mt-2 p-0 flex flex-col gap-1.5">
              {nearest.map(n => (
                <li key={n.faq?.faq?.id} className="flex flex-wrap gap-x-2">
                  <span className="tabular text-muted">{n.similarity.toFixed(2)}</span>
                  <span className="break-words">{n.faq?.faq?.question}</span>
                  {n.wording && n.wording !== n.faq?.faq?.question && (
                    <span className="text-muted break-words">(тохирсон: {n.wording})</span>
                  )}
                  <span className={n.wouldServe ? 'text-approve font-medium' : n.wouldOffer ? 'font-medium' : 'text-muted'}>
                    — {verdict(n, result.test.offerSimilarity)}
                  </span>
                </li>
              ))}
            </ol>
          )}
        </div>
      )}
    </section>
  );
}

type DialogProps = { view: api.FaqView; onDone(message: string): void; onCancel(): void };

/** Runs a change; the server's refusal shows in the dialog. */
function useSubmit(onDone: (message: string) => void) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const run = async (action: () => Promise<unknown>, message: string) => {
    setBusy(true);
    setError(null);
    try {
      await action();
      onDone(message);
    } catch (e) {
      setError(api.messageOf(e));
    } finally {
      setBusy(false);
    }
  };
  return { busy, error, setError, run };
}

/** A new answer, or an edit of one: the question, its other wordings, the answer and the provisions. */
function TextDialog({ view, onDone, onCancel }: Omit<DialogProps, 'view'> & { view: api.FaqView | null }) {
  const f = view?.faq ?? null;
  const [question, setQuestion] = useState(f?.question ?? '');
  const [wordings, setWordings] = useState((f?.wordings ?? []).join('\n'));
  const [answer, setAnswer] = useState(f?.answer ?? '');
  const [picked, setPicked] = useState<api.FaqProvision[]>(view?.provisions ?? []);
  const [q, setQ] = useState('');
  const [found, setFound] = useState<api.FaqProvision[] | null>(null);
  const [searchError, setSearchError] = useState<string | null>(null);
  const { busy, error, setError, run } = useSubmit(onDone);

  const search = async () => {
    if (!q.trim()) return;
    setSearchError(null);
    try {
      setFound(await api.faqProvisions(q.trim()));
    } catch (e) {
      setFound(null);
      setSearchError(api.messageOf(e));
    }
  };
  // Enter searches, and does not save the whole form.
  const onSearchKey = (e: KeyboardEvent<HTMLInputElement>) => {
    if (e.key === 'Enter') { e.preventDefault(); void search(); }
  };
  const has = (p: api.FaqProvision) => picked.some(x => x.chunkId === p.chunkId);

  const submit = () => {
    const text: api.FaqText = {
      question: question.trim(),
      wordings: wordings.split('\n').map(s => s.trim()).filter(Boolean),
      answer: answer.trim(),
      chunkIds: picked.map(p => p.chunkId ?? '').filter(Boolean),
    };
    if (!text.chunkIds.length) { setError('Хариултыг дор хаяж нэг хуулийн заалтад үндэслэнэ.'); return; }
    void run(() => (f ? api.editFaq(f.id, text, f.writtenAt ?? '') : api.writeFaq(text)),
      f ? 'Хадгаллаа. Хариулт ноорог боллоо: албан тушаалтан батална.'
        : 'Ноорог хадгалагдлаа. Бичээгүй өөр албан тушаалтан батална.');
  };

  return (
    <Dialog wide title={f ? 'Хариулт засах' : 'Шинэ хариулт'} submitLabel={busy ? 'Хадгалж байна…' : 'Хадгалах'}
            busy={busy} error={error} onSubmit={submit} onCancel={onCancel}
            description={f?.status === 'approved'
              ? 'Батлагдсан хариултыг засвал дахин ноорог болж, батлагдах хүртэл иргэдэд өгөхгүй.'
              : 'Хадгалсны дараа бичээгүй өөр албан тушаалтан батална.'}>
      <Field label="Асуулт" hint="Иргэнд хариултын хамт харагдана.">
        <input className={FIELD} value={question} onChange={e => setQuestion(e.target.value)}
               required minLength={5} maxLength={300} />
      </Field>
      <Field label="Өөр хэлбэрээр асуух нь"
             hint="Иргэд ингэж асууж болно: мөр бүрт нэг, 10 хүртэл. Иргэнд харагдахгүй, зөвхөн тааруулахад хэрэглэнэ.">
        <textarea className={AREA} rows={3} value={wordings} onChange={e => setWordings(e.target.value)} />
      </Field>
      <Field label="Хариулт" hint="1500 тэмдэгт хүртэл. Торгууль, хугацааг хуулийн заалтаас яг хуулж бичнэ үү.">
        <textarea className={AREA} rows={5} value={answer} onChange={e => setAnswer(e.target.value)}
                  required minLength={5} maxLength={1500} />
      </Field>
      <fieldset className="m-0 p-0 border-0 flex flex-col gap-1.5">
        <legend className="text-[12.5px] font-medium text-muted mb-1.5">
          Хуулийн заалт ({picked.length}/{MAX_PROVISIONS})
        </legend>
        {picked.length > 0 && (
          <ul aria-label="Сонгосон заалт" className="list-none m-0 p-0 flex flex-col gap-1">
            {picked.map(p => (
              <li key={p.chunkId} className="flex items-center gap-2 text-[13px]">
                <span className={'flex-1 break-words ' + (p.inForce ? '' : 'text-reject')}>
                  {p.inForce ? p.citation : `${p.chunkId} — хүчингүй`} <span className="text-muted">· {p.lawId}</span>
                </span>
                <button type="button" className={BUTTON}
                        onClick={() => setPicked(picked.filter(x => x.chunkId !== p.chunkId))}
                        aria-label={`${p.citation ?? p.chunkId} хасах`}>Хасах</button>
              </li>
            ))}
          </ul>
        )}
        <div className="flex gap-2">
          <label htmlFor="faq-provision" className="sr-only">Заалт хайх</label>
          <input id="faq-provision" className={FIELD} value={q} onChange={e => setQ(e.target.value)}
                 onKeyDown={onSearchKey} placeholder="Хайх үг, эсвэл durem:2.1" />
          <button type="button" className={BUTTON + ' h-10 shrink-0'} onClick={() => void search()}>Хайх</button>
        </div>
        {searchError && <p role="alert" className="m-0 text-[13px] text-reject">{searchError}</p>}
        {found && (found.length
          ? (
            <ul aria-label="Хайлтын үр дүн" className="list-none m-0 p-0 flex flex-col gap-1.5 max-h-64 overflow-y-auto">
              {found.map(p => (
                <li key={p.chunkId} className="flex items-start gap-2 text-[13px]">
                  <span className="flex-1 min-w-0">
                    <span className="font-medium">{p.citation}</span> <span className="text-muted">· {p.lawId}</span>
                    <span className="block text-muted line-clamp-2 break-words">{p.text}</span>
                  </span>
                  <button type="button" className={BUTTON} disabled={has(p) || picked.length >= MAX_PROVISIONS}
                          onClick={() => setPicked([...picked, p])}
                          aria-label={`${p.citation ?? p.chunkId} нэмэх`}>{has(p) ? 'Нэмсэн' : 'Нэмэх'}</button>
                </li>
              ))}
            </ul>
          )
          : <p className="m-0 text-[13px] text-muted">Заалт олдсонгүй.</p>)}
      </fieldset>
    </Dialog>
  );
}

/** The text as it will be served, read once more, then approved: the version read is the one approved. */
function ApproveDialog({ view, onDone, onCancel }: DialogProps) {
  const f = view.faq!;
  const { busy, error, run } = useSubmit(onDone);
  return (
    <Dialog wide title="Хариулт батлах" submitLabel={busy ? 'Баталж байна…' : 'Батлах'} busy={busy} error={error}
            onCancel={onCancel}
            onSubmit={() => void run(() => api.approveFaq(f.id, f.writtenAt ?? ''),
              'Батлагдлаа. Энэ асуултад иргэдэд шууд өгнө.')}
            description="Батласны дараа ойролцоо асуултад энэ хариултыг загварын оронд шууд өгнө. Бүтэн уншаад, иш татсан заалттай тулгана уу.">
      <p className="m-0 text-[14px] font-semibold break-words">{f.question}</p>
      <p className="m-0 text-[14px] leading-[1.55] whitespace-pre-line break-words">{f.answer}</p>
      <ul aria-label="Иш татсан заалт" className="list-none m-0 p-0 flex flex-col gap-2 text-[13px]">
        {(view.provisions ?? []).map(p => (
          <li key={p.chunkId}>
            <span className="font-medium">{p.citation}</span> <span className="text-muted">· {p.lawId}</span>
            <blockquote className="m-0 mt-0.5 pl-3 border-l-2 border-line text-muted whitespace-pre-line break-words">
              {p.text}
            </blockquote>
          </li>
        ))}
      </ul>
    </Dialog>
  );
}

function RetireDialog({ view, onDone, onCancel }: DialogProps) {
  const f = view.faq!;
  const { busy, error, run } = useSubmit(onDone);
  return (
    <Dialog title="Хариулт цуцлах" danger submitLabel={busy ? 'Цуцалж байна…' : 'Цуцлах'} busy={busy} error={error}
            onCancel={onCancel}
            onSubmit={() => void run(() => api.retireFaq(f.id), 'Цуцаллаа. Иргэдэд өгөхөө болино.')}
            description="Цуцалсан хариултыг иргэдэд өгөхөө болино. Түүх нь хадгалагдана; засвараар дахин ноорог болгож болно.">
      <p className="m-0 text-[14px] break-words">{f.question}</p>
    </Dialog>
  );
}
