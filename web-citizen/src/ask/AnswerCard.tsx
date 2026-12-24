import { useEffect, type ReactNode } from 'react';
import { Link } from 'react-router';
import type { Answer, Citation, Deadline, Option, Penalty } from '../api/chat';
import { useLaws } from '../laws/LawsContext';
import {
  chunkLabel, citationLabel, CONFIRM_START, dayBasisNote, deadlineKind, deadlineSpan, detentionTerm, fineMnt,
  fineUnits, licenceTerm, safeUrl, subjectLabel,
} from '../lib/format';
import { AlertIcon, ChevronIcon, ClockIcon, DocIcon, ExternalIcon, InfoIcon, ShieldIcon } from '../ui/icons';

/** Shown when the backend sent no disclaimer of its own, which it always does. */
const FALLBACK_DISCLAIMER = 'Энэ нь мэдээллийн зорилготой хариулт бөгөөд хууль зүйн зөвлөгөө биш. '
  + 'Эцсийн шийдвэрийг эрх бүхий албан тушаалтан, эсхүл шүүх гаргана.';

const text = (s: string | null | undefined) => (s ?? '').trim();

/** AnswerContract.isGrounded: at least one provision behind it, and the model did not give up. */
export function grounded(a: Answer): boolean {
  return a.grounded !== false && !!a.confidence && a.confidence !== 'INSUFFICIENT' && (a.citations?.length ?? 0) > 0;
}

/**
 * One validated answer. Everything here is the backend's: this card lays it
 * out and labels where each part comes from. The figures are tool results the
 * backend checked; the prose is the model's; a quote is shown only when the
 * backend found it word for word in the provision.
 */
export function AnswerCard({ answer }: { answer: Answer }) {
  const { byId, ensure } = useLaws();
  // An answer arrived, so the backend is up: the list of laws can be read now if it was not.
  useEffect(ensure, [ensure]);

  const disclaimer = text(answer.disclaimer) || FALLBACK_DISCLAIMER;
  const escalation = text(answer.escalation);

  if (!grounded(answer)) {
    return (
      <Card>
        <div className="p-4 flex items-start gap-3">
          <span className="w-7 h-7 rounded-lg bg-tint text-accent flex items-center justify-center shrink-0">
            <InfoIcon className="w-4 h-4" />
          </span>
          <div className="min-w-0 space-y-2 text-[16px] leading-[1.6]">
            <p className="font-medium whitespace-pre-line break-words">
              {text(answer.situationSummary) || 'Энэ асуултад хуулийн үндэслэлтэй хариулт олдсонгүй.'}
            </p>
            {escalation && <p className="whitespace-pre-line break-words">{escalation}</p>}
            <p className="text-muted">
              Нөхцөл байдлаа өөр үгээр, илүү дэлгэрэнгүй бичээд дахин асууж болно.{' '}
              <Link to="/help" className="text-accent font-medium underline underline-offset-2">
                Тусламж, яаралтай дугаар
              </Link>
            </p>
          </div>
        </div>
        <Disclaimer>{disclaimer}</Disclaimer>
      </Card>
    );
  }

  const steps = (answer.immediateSteps ?? []).map(text).filter(Boolean);
  const options = (answer.options ?? []).filter(o => text(o.labelMn) || text(o.descriptionMn));
  const deadlines = answer.deadlines ?? [];
  const citations = answer.citations ?? [];
  const summary = text(answer.situationSummary);

  return (
    <Card>
      <div className="p-4 space-y-5">
        {answer.reviewed && <ReviewedNote reviewed={answer.reviewed} />}
        {summary && <p className="text-[16px] leading-[1.65] whitespace-pre-line break-words">{summary}</p>}

        {answer.confidence === 'LOW' && (
          <div className="flex items-start gap-2.5 rounded-xl bg-amber-tint px-3 py-2.5">
            <AlertIcon className="w-4 h-4 text-amber shrink-0 mt-0.5" />
            <p className="text-[14px] leading-[1.55]">
              Энэ хариултын үндэслэл хангалтгүй байж болзошгүй. Доорх эх заалтыг уншиж, холбогдох байгууллагаас
              лавлана уу.
            </p>
          </div>
        )}

        {steps.length > 0 && (
          <Section title="Одоо хийх зүйл">
            <ol className="space-y-2">
              {steps.map((step, i) => (
                <li key={i} className="flex items-start gap-2.5">
                  <span aria-hidden className="tabular w-6 h-6 rounded-md bg-tint text-accent text-[13px] font-bold flex items-center justify-center shrink-0 mt-px">
                    {i + 1}
                  </span>
                  <span className="text-[16px] leading-[1.55] whitespace-pre-line break-words min-w-0">{step}</span>
                </li>
              ))}
            </ol>
          </Section>
        )}

        {options.length > 0 && (
          <Section title="Боломжит сонголтууд" note="Дараалал нь зөвлөмж биш. Аль нь тохирохыг та өөрөө шийднэ.">
            <ul className="space-y-2">
              {options.map((option, i) => (
                <OptionRow key={i} option={option} deadlines={deadlines} citations={citations} />
              ))}
            </ul>
          </Section>
        )}

        {answer.penalty && <PenaltyBlock penalty={answer.penalty} />}

        {deadlines.length > 0 && (
          <Section title="Хугацаа">
            <ul className="space-y-2">
              {deadlines.map((deadline, i) => <DeadlineRow key={deadline.id ?? i} deadline={deadline} />)}
            </ul>
          </Section>
        )}

        {escalation && (
          <div className="flex items-start gap-2.5 rounded-xl border border-line bg-surface px-3 py-2.5">
            <InfoIcon className="w-4 h-4 text-accent shrink-0 mt-0.5" />
            <div className="min-w-0">
              <h3 className="text-[14px] font-semibold text-muted">Хаана хандах вэ</h3>
              <p className="text-[15px] leading-[1.55] whitespace-pre-line break-words">{escalation}</p>
            </div>
          </div>
        )}

        <Section title="Хуулийн эх заалт">
          <div className="rounded-xl border border-line divide-y divide-line overflow-hidden">
            {citations.map((citation, i) => (
              <CitationRow key={citation.chunkId ?? i} citation={citation} label={citationLabel(citation, byId)}
                           url={safeUrl(citation.lawId ? byId.get(citation.lawId)?.sourceUrl : null)} />
            ))}
          </div>
        </Section>
      </div>
      <Disclaimer>{disclaimer}</Disclaimer>
    </Card>
  );
}

function Card({ children }: { children: ReactNode }) {
  return (
    <article aria-label="Хариулт" className="bg-card border border-line rounded-card overflow-hidden" data-testid="answer">
      <div className="px-4 pt-3.5 flex items-center gap-2">
        <span className="w-5 h-5 rounded-md bg-tint text-accent flex items-center justify-center shrink-0">
          <ShieldIcon className="w-3 h-3" />
        </span>
        <span className="text-[13px] font-semibold text-muted">Замын Хууль · Хариулт</span>
      </div>
      {children}
    </article>
  );
}

function Section({ title, note, children }: { title: string; note?: string; children: ReactNode }) {
  return (
    <section className="space-y-2">
      <div>
        <h3 className="text-[14px] font-semibold tracking-[0.01em] text-muted">{title}</h3>
        {note && <p className="text-[13px] text-muted leading-snug">{note}</p>}
      </div>
      {children}
    </section>
  );
}

/**
 * An answer staff wrote in advance and a second reviewer approved, served in
 * place of the model's (FaqService). It answers the question it was written
 * for, shown here so the reader can tell whether that is theirs: it was
 * chosen because their question is close to it, not because it is the same.
 */
function ReviewedNote({ reviewed }: { reviewed: NonNullable<Answer['reviewed']> }) {
  const question = text(reviewed.question);
  const day = (reviewed.approvedAt ?? '').slice(0, 10);
  return (
    <div data-testid="reviewed" className="flex items-start gap-2.5 rounded-xl border border-line bg-surface px-3 py-2.5">
      <ShieldIcon className="w-4 h-4 text-accent shrink-0 mt-0.5" />
      <div className="min-w-0 text-[14px] leading-[1.55]">
        <p className="font-semibold">
          Хянагдсан хариулт{day && <span className="font-normal text-muted"> · {day}</span>}
        </p>
        {question && <p className="break-words">«{question}»</p>}
        <p className="text-muted">
          Энэ асуултад ажилтан урьдчилан бичиж, өөр хянагч баталсан хариулт. Таны асуулт үүнээс өөр бол илүү
          тодорхой бичээд дахин асууна уу.
        </p>
      </div>
    </div>
  );
}

/** The backend's fixed text, under every answer. */
function Disclaimer({ children }: { children: ReactNode }) {
  return (
    <p className="px-4 py-3 border-t border-line bg-surface/60 text-[13px] leading-[1.55] text-muted" data-testid="disclaimer">
      {children}
    </p>
  );
}

/** One way to go on. Options are alternatives: nothing here marks one as the better. */
function OptionRow({ option, deadlines, citations }: { option: Option; deadlines: Deadline[]; citations: Citation[] }) {
  const { byId } = useLaws();
  const deadline = option.deadlineId == null ? undefined : deadlines.find(d => d.id === option.deadlineId);
  const cost = text(option.costMn);
  const sources = [...new Set((option.citationChunkIds ?? []).map(id => chunkLabel(id, byId, citations)).filter(Boolean))];
  return (
    <li className="rounded-xl border border-line px-3 py-2.5 space-y-1">
      {text(option.labelMn) && <p className="text-[16px] font-semibold leading-snug break-words">{text(option.labelMn)}</p>}
      {text(option.descriptionMn) && (
        <p className="text-[15px] leading-[1.55] whitespace-pre-line break-words">{text(option.descriptionMn)}</p>
      )}
      {(cost || deadline || sources.length > 0) && (
        <dl className="pt-1 space-y-0.5 text-[14px] leading-[1.5] text-muted">
          {cost && <Fact name="Зардал">{cost}</Fact>}
          {deadline && <Fact name="Хугацаа">{deadlineSpan(deadline)}</Fact>}
          {sources.length > 0 && <Fact name="Үндэслэл">{sources.join('; ')}</Fact>}
        </dl>
      )}
    </li>
  );
}

function Fact({ name, children }: { name: string; children: ReactNode }) {
  return (
    <div className="flex gap-1.5">
      <dt className="shrink-0">{name}:</dt>
      <dd className="text-ink min-w-0 break-words">{children}</dd>
    </div>
  );
}

const COLUMNS = ['', 'sm:grid-cols-1', 'sm:grid-cols-2', 'sm:grid-cols-3'];

/**
 * What the law prescribes, as the backend read it: the amounts are never the
 * model's. Whether an official has signed the row off is said in words, and
 * so is who sets the amount in a real case.
 */
function PenaltyBlock({ penalty }: { penalty: Penalty }) {
  const money = fineMnt(penalty);
  const units = fineUnits(penalty);
  const licence = licenceTerm(penalty);
  const detention = detentionTerm(penalty);
  const subject = subjectLabel(penalty.subject);

  const cells: { label: string; value: string; sub?: string | null }[] = [];
  if (money || units) cells.push({ label: 'Торгууль', value: (money ?? units)!, sub: money ? units : null });
  if (licence) cells.push({ label: 'Жолоодох эрх хасах', value: licence });
  if (detention) cells.push({ label: 'Эсхүл баривчлах', value: detention, sub: 'Торгохын оронд оногдуулж болно' });
  if (cells.length === 0) return null;

  return (
    <Section title={penalty.verified ? 'Хуульд заасан шийтгэл' : 'Тооцоолсон шийтгэлийн хэмжээ'}>
      <div data-testid="penalty" className={'grid grid-cols-1 ' + COLUMNS[cells.length]
        + ' rounded-xl border border-line divide-y sm:divide-y-0 sm:divide-x divide-line overflow-hidden'}>
        {cells.map(cell => (
          <div key={cell.label} className="px-3 py-2.5 min-w-0">
            <p className="text-[13px] font-medium text-muted">{cell.label}</p>
            <p className="tabular text-[18px] font-bold tracking-[-0.01em] leading-snug break-words">{cell.value}</p>
            {cell.sub && <p className="tabular text-[13px] text-muted leading-snug">{cell.sub}</p>}
          </div>
        ))}
      </div>
      <p className="text-[13px] leading-[1.55] text-muted">
        {subject && <>Хамаарах этгээд: {subject}. </>}
        {penalty.verified
          ? 'Эрх бүхий албан тушаалтан хянаж баталгаажуулсан заалтад үндэслэв. '
          : 'Хуулийн бичвэрээс автоматаар уншсан тооцоолол бөгөөд албан ёсоор хянагдаагүй. '}
        Эцсийн хэмжээг эрх бүхий албан тушаалтан, эсхүл шүүх тогтооно.
      </p>
    </Section>
  );
}

/**
 * A window of time with how its days are counted and what starts the clock,
 * always both: without them the number cannot be turned into a date. This
 * card never computes the date itself.
 */
function DeadlineRow({ deadline }: { deadline: Deadline }) {
  const { byId } = useLaws();
  const trigger = text(deadline.triggerEventMn);
  const consequence = text(deadline.consequenceMn);
  const source = chunkLabel(deadline.chunkId, byId);
  return (
    <li className="rounded-xl border border-line px-3 py-2.5 flex items-start gap-2.5" data-testid="deadline">
      <ClockIcon className="w-4 h-4 text-accent shrink-0 mt-0.5" />
      <div className="min-w-0 space-y-1">
        <p className="text-[16px] leading-snug">
          <span className="text-muted">{deadlineKind(deadline.kind)}: </span>
          <strong className="tabular font-bold">{deadlineSpan(deadline)}</strong>
        </p>
        <p className="text-[14px] leading-[1.5] text-muted">{dayBasisNote(deadline)}</p>
        {trigger
          ? <p className="text-[14px] leading-[1.5] break-words"><span className="text-muted">Тоолж эхлэх үе: </span>{trigger}</p>
          : <p className="text-[14px] leading-[1.5] font-medium text-amber">{CONFIRM_START}</p>}
        {consequence && (
          <p className="text-[14px] leading-[1.5] break-words">
            <span className="text-muted">Хэтрүүлбэл: </span>{consequence}
          </p>
        )}
        {source && <p className="text-[13px] leading-[1.5] text-muted">Үндэслэл: {source}</p>}
      </div>
    </li>
  );
}

/**
 * One provision the answer stands on. The quote is the law's own wording
 * (the backend drops one it cannot find in the provision); "why" is the
 * assistant's explanation and is labelled as such; the link is the law's page
 * on legalinfo.mn, where the whole text can be read.
 */
function CitationRow({ citation, label, url }: { citation: Citation; label: string; url: string | null }) {
  const quote = text(citation.quote);
  const why = text(citation.whyRelevant);
  return (
    <details className="group disclose" data-testid="citation">
      <summary className="flex items-center gap-2.5 min-h-11 px-3 py-3 cursor-pointer list-none [&::-webkit-details-marker]:hidden hover:bg-surface transition-colors">
        <DocIcon className="w-4 h-4 text-accent shrink-0" />
        <span className="flex-1 min-w-0 text-[15px] font-medium leading-snug break-words">{label}</span>
        <ChevronIcon className="w-4 h-4 text-muted shrink-0 transition-transform duration-150 group-open:duration-200 ease-out group-open:rotate-180" />
      </summary>
      <div className="px-3 pb-3 pt-0.5 space-y-2">
        {quote && (
          <figure className="space-y-1">
            <figcaption className="text-[13px] font-medium text-muted">Хуулийн бичвэрээс</figcaption>
            <blockquote className="border-l-2 border-accent/50 pl-3 text-[15px] leading-[1.6] whitespace-pre-line break-words">
              {quote}
            </blockquote>
          </figure>
        )}
        {why && (
          <div className="space-y-0.5">
            <p className="text-[13px] font-medium text-muted">Туслахын тайлбар</p>
            <p className="text-[14px] leading-[1.55] whitespace-pre-line break-words">{why}</p>
          </div>
        )}
        {url ? (
          <a href={url} target="_blank" rel="noopener noreferrer"
             className="inline-flex items-center gap-1.5 min-h-11 text-[14px] font-medium text-accent underline underline-offset-2">
            Хуулийн бүрэн эхийг legalinfo.mn сайтаас унших
            <ExternalIcon className="w-3.5 h-3.5" />
          </a>
        ) : (!quote && !why && <p className="text-[14px] text-muted">Заалтын бичвэрийг legalinfo.mn сайтаас уншина уу.</p>)}
      </div>
    </details>
  );
}
