// Citizens' questions, as stored: when, which law chunks were found and cited,
// whether the answer held up and, when it did not, which check it failed
// (010_refusal_reason.sql). The question and the answer themselves are
// encrypted; a super-admin opens one at a time, after writing why, and the
// database records that before it hands them over.
import { useCallback, useState, type ReactNode } from 'react';
import * as api from '../api/client';
import { when } from '../lib/events';
import { Dialog, Field } from '../ui/Dialog';
import { Alert, BUTTON } from './AdminLayout';
import { PAGE, usePaged } from './usePaged';

export const REASON_MIN = 10;

const CONFIDENCE: Record<string, string> = {
  HIGH: 'Өндөр', MEDIUM: 'Дунд', LOW: 'Бага', INSUFFICIENT: 'Үндэслэлгүй',
};

// Why the model's answer was refused, as AnswerValidator words it (English, as
// the backend logs it), in the admin site's words. Every refusal reaches the
// citizen as the same card; this says which check it failed.
const REFUSALS: [prefix: string, label: string][] = [
  ['answer cut at the token limit', 'Хариулт хэт урт болж тасарсан'],
  ['unparseable model output', 'Загварын хариултыг уншиж чадсангүй'],
  ['no citation or confidence INSUFFICIENT', 'Эх заалтгүй, эсвэл загвар «үндэслэл хангалтгүй» гэсэн'],
  ['option without citation', 'Эх заалтгүй сонголт'],
  ['citation to a chunk no tool returned', 'Хайлтад гараагүй заалтыг иш татсан'],
  ['option cites a chunk no tool returned', 'Сонголт нь хайлтад гараагүй заалтыг иш татсан'],
  // Not refused since 2026-12-24 (the link is dropped); older rows still say so.
  ['option links an unknown deadline', 'Сонголт нь байхгүй хугацаатай холбогдсон'],
  ['the answer only restates the question', 'Асуултыг давтахаас өөр юу ч хэлээгүй'],
  ['figure in text not returned by calculatePenalty', 'Торгуулийн хэрэгслээс ирээгүй дүн бичсэн'],
  ['duration in text not returned by a tool', 'Хэрэгслээс ирээгүй хугацаа бичсэн'],
  ['not Mongolian', 'Монгол бус хэл холилдсон'],
];

/** The label for a refusal reason, and what follows its rule (a chunk id, a figure), if anything. */
export function refusal(reason: string): { label: string; detail: string | null } {
  for (const [prefix, label] of REFUSALS) {
    if (reason.startsWith(prefix)) {
      const rest = reason.slice(prefix.length).replace(/^:\s*/, '').trim();
      return { label, detail: rest || null };
    }
  }
  return { label: reason, detail: null };
}

function RefusalCell({ reason }: { reason: string | null | undefined }) {
  if (!reason) return <span className="text-muted">—</span>;
  const { label, detail } = refusal(reason);
  return (
    <span title={reason}>
      {label}
      {detail && <span className="block font-mono text-[12px] text-muted break-all">{detail}</span>}
    </span>
  );
}

export function QuestionsPage() {
  const [ungroundedOnly, setUngroundedOnly] = useState(false);
  const fetchPage = useCallback(
    (before: number | undefined) => api.questions({ before, ungroundedOnly, limit: PAGE }), [ungroundedOnly]);
  const { rows, setRows, more, error, loading, loadMore } = usePaged(fetchPage);
  const [opening, setOpening] = useState<api.QuestionRow | null>(null);

  const opened = (id: number) =>
    setRows(rs => rs.map(r => (r.id === id ? { ...r, reads: r.reads + 1 } : r)));

  return (
    <>
      <Alert>{error}</Alert>
      <section aria-label="Асуултууд" className="w-full max-w-[120ch] mx-auto p-4 sm:p-6">
        <div className="flex items-center gap-4 mb-1">
          <h2 className="text-[13px] font-semibold text-muted m-0">Иргэдийн асуулт</h2>
          <label className="ml-auto text-[13px] text-muted inline-flex items-center gap-1.5">
            <input type="checkbox" checked={ungroundedOnly} onChange={e => setUngroundedOnly(e.target.checked)} />
            Зөвхөн үндэслэлгүй хариулт
          </label>
        </div>
        <p className="m-0 mb-3 text-[12px] text-muted">
          Асуулт, хариулт шифрлэгдсэн. Үзэх бүрт шалтгаан бичигдэж, «Үзсэн тэмдэглэл»-д үлдэнэ. 1 жилийн дараа автоматаар устна.
        </p>
        <div className="bg-card border border-line rounded-card overflow-x-auto">
          <table className="w-full text-[13px] border-collapse">
            <thead>
              <tr className="text-left text-[12.5px] text-muted border-b border-line">
                <th className="font-medium px-3 py-2.5">#</th>
                <th className="font-medium px-3 py-2.5">Хэзээ</th>
                <th className="font-medium px-3 py-2.5">Итгэл</th>
                <th className="font-medium px-3 py-2.5">Татгалзсан шалтгаан</th>
                <th className="font-medium px-3 py-2.5">Иш татсан</th>
                <th className="font-medium px-3 py-2.5 text-right">Хугацаа</th>
                <th className="font-medium px-3 py-2.5 text-right">Үзсэн</th>
                <th className="px-3 py-2.5"><span className="sr-only">Үйлдэл</span></th>
              </tr>
            </thead>
            <tbody>
              {rows.map(q => (
                <tr key={q.id} className="border-b border-line/70 last:border-0 align-top">
                  <td className="px-3 py-2.5 tabular text-muted">{q.id}</td>
                  <td className="px-3 py-2.5 tabular whitespace-nowrap text-[12.5px]">{when(q.askedAt)}</td>
                  <td className="px-3 py-2.5 whitespace-nowrap">
                    <span className={q.grounded ? 'text-approve' : 'text-reject'}>
                      {CONFIDENCE[q.confidence ?? ''] ?? q.confidence ?? '—'}
                    </span>
                    {q.refused && <span className="ml-1.5 text-[12px] text-qa" title="Загварын хариулт шалгалтад тэнцээгүй">· татгалзсан</span>}
                  </td>
                  <td className="px-3 py-2.5 text-[12.5px] min-w-[18ch]" data-testid="refusal">
                    <RefusalCell reason={q.refusalReason} />
                  </td>
                  <td className="px-3 py-2.5 font-mono text-[12.5px] break-all">{(q.citedIds ?? []).join(', ') || '—'}</td>
                  <td className="px-3 py-2.5 tabular text-right whitespace-nowrap">
                    {q.latencyMs != null ? `${(q.latencyMs / 1000).toFixed(1)} с` : '—'}
                  </td>
                  <td className="px-3 py-2.5 tabular text-right">{q.reads}</td>
                  <td className="px-3 py-2 text-right">
                    <button type="button" className={BUTTON} onClick={() => setOpening(q)}
                            aria-label={`Асуулт ${q.id} үзэх`}>Үзэх</button>
                  </td>
                </tr>
              ))}
              {!rows.length && (
                <tr><td colSpan={8} className="px-3 py-3 text-muted">{loading ? 'Ачаалж байна…' : error ?? 'Асуулт байхгүй байна.'}</td></tr>
              )}
            </tbody>
          </table>
        </div>
        {more && <button type="button" onClick={() => void loadMore()} disabled={loading} className={BUTTON + ' mt-3.5'}>Цааш</button>}
      </section>
      {opening && <RevealDialog row={opening} onOpened={opened} onClose={() => setOpening(null)} />}
    </>
  );
}

function RevealDialog({ row, onOpened, onClose }: { row: api.QuestionRow; onOpened(id: number): void; onClose(): void }) {
  const [reason, setReason] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [shown, setShown] = useState<api.Revealed | null>(null);

  if (shown) return <Revealed revealed={shown} onClose={onClose} />;

  const submit = async () => {
    if (reason.trim().length < REASON_MIN) {
      setError(`Шалтгаанаа дор хаяж ${REASON_MIN} тэмдэгтээр бичнэ үү.`);
      return;
    }
    setBusy(true);
    setError(null);
    try {
      const r = await api.revealQuestion(row.id, reason.trim());
      onOpened(row.id);
      setShown(r);
    } catch (e) {
      setError(api.messageOf(e));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Dialog title={`Асуулт #${row.id}-г үзэх`} submitLabel={busy ? 'Нээж байна…' : 'Шалтгаанаа бүртгээд үзэх'}
            busy={busy} error={error} onSubmit={() => void submit()} onCancel={onClose}
            description={<>Иргэний асуултад хувийн мэдээлэл байж болно. Үзсэн тань, огноо, доорх шалтгаан
              <b className="text-ink"> өөрчлөх боломжгүйгээр</b> бүртгэгдэнэ.</>}>
      <Field label="Үзэх шалтгаан" hint={`${reason.trim().length} / 1000 · дор хаяж ${REASON_MIN}`}>
        <textarea value={reason} onChange={e => setReason(e.target.value)} rows={3} maxLength={1000} required
                  placeholder="Жишээ нь: 12-р сарын 20-ны гомдлын дагуу хариултыг шалгаж байна"
                  className="w-full bg-surface border border-field rounded-lg px-3 py-2 text-[14px] text-ink resize-y" />
      </Field>
    </Dialog>
  );
}

function Revealed({ revealed, onClose }: { revealed: api.Revealed; onClose(): void }) {
  const a = revealed.answer;
  const list = (items: string[] | null | undefined) =>
    items && items.length ? <ul className="m-0 pl-5 text-[13.5px] text-ink">{items.map((s, i) => <li key={i}>{s}</li>)}</ul> : null;
  return (
    <Dialog title={`Асуулт #${revealed.id}`} submitLabel={null} onCancel={onClose} wide
            description={`Үзсэн тань бүртгэгдлээ (тэмдэглэл #${revealed.accessId}).`}>
      <Block title="Асуулт">
        <p className="m-0 text-[14px] text-ink whitespace-pre-wrap" data-testid="question">{revealed.question}</p>
      </Block>
      {a && (
        <Block title={`Хариулт · итгэл: ${CONFIDENCE[a.confidence ?? ''] ?? a.confidence ?? '—'}`}>
          {a.situationSummary && <p className="m-0 text-[13.5px] text-ink">{a.situationSummary}</p>}
          {list(a.immediateSteps)}
          {list(a.options?.map(o => [o.labelMn, o.descriptionMn].filter(Boolean).join(': ')))}
          {list(a.citations?.map(c => [c.chunkId, c.whyRelevant].filter(Boolean).join(' — ')))}
          {a.escalation && <p className="m-0 text-[12.5px] text-muted">{a.escalation}</p>}
        </Block>
      )}
    </Dialog>
  );
}

function Block({ title, children }: { title: string; children: ReactNode }) {
  return (
    <div className="flex flex-col gap-1.5">
      <h3 className="m-0 text-[12.5px] font-semibold text-muted uppercase tracking-wide">{title}</h3>
      {children}
    </div>
  );
}
