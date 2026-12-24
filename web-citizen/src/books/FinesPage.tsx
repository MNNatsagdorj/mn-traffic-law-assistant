import { useDeferredValue, useMemo, useState } from 'react';
import { fines, type FinePart, type Sanction } from '../api/chat';
import { useLaws } from '../laws/LawsContext';
import { detentionTerm, grouped, lawTitle, licenceTerm, partFine, safeUrl, subjectLabel } from '../lib/format';
import { ChevronIcon, ExternalIcon } from '../ui/icons';
import { Filter, fold, Loading, Marked, Nothing, Preview, previewLine, ReadFailed, SearchField, withoutNumber } from './Find';
import { useRead } from './useRead';

/** "14.7 дугаар зүйл. Замын хөдөлгөөний ..." → "Замын хөдөлгөөний ...", for the filter. */
function shortTitle(title: string): string {
  const at = title.indexOf('. ');
  return at > 0 && at < 30 ? title.slice(at + 2) : title;
}

/**
 * Торгууль: the fines of the traffic articles of Зөрчлийн тухай хууль, part
 * by part. The text of each part is the law's own; every amount is the
 * backend's, a parsed row times the statutory unit. Whether an official has
 * signed the amounts off is said on the page, as on an answer.
 */
export function FinesPage() {
  const { data, failed, retry } = useRead(fines);
  const { byId } = useLaws();
  const [query, setQuery] = useState('');
  const [article, setArticle] = useState('');
  const deferred = useDeferredValue(query);

  const articles = useMemo(() => (data?.articles ?? []).map(a => ({
    key: `${a.lawId}:${a.article}`,
    lawId: a.lawId ?? '',
    article: a.article ?? '',
    title: a.title ?? a.article ?? '',
    parts: (a.parts ?? []).map(p => ({ ...p, sanctions: p.sanctions ?? [], folded: fold(p.text) })),
  })), [data]);
  const options = useMemo(() => articles.map(a => ({ value: a.key, label: shortTitle(a.title), badge: a.article })),
    [articles]);

  const needle = fold(deferred);
  const shown = articles
    .filter(a => !article || a.key === article)
    .map(a => ({ ...a, parts: needle ? a.parts.filter(p => p.folded.includes(needle)) : a.parts }))
    .filter(a => a.parts.length > 0);
  const count = shown.reduce((n, a) => n + a.parts.length, 0);

  const all = articles.flatMap(a => a.parts.flatMap(p => p.sanctions));
  const estimated = all.some(s => !s.verified);
  const law = articles[0] ? byId.get(articles[0].lawId) : undefined;
  const url = safeUrl(law?.sourceUrl);

  return (
    <section className="flex-1 overflow-y-auto px-4 sm:px-6 py-5">
      <div className="max-w-[720px] mx-auto space-y-3 pb-6">
        {/* On a phone the unit goes under the text, which keeps the full width. */}
        <div className="flex flex-col gap-2 sm:flex-row sm:items-start sm:justify-between sm:gap-3 px-0.5">
          <div className="min-w-0">
            <h2 className="text-[22px] font-bold tracking-[-0.02em]">Торгууль</h2>
            <p className="text-[14px] text-muted leading-snug">
              {lawTitle(law) ?? 'Зөрчлийн тухай хууль'}: замын хөдөлгөөнтэй холбоотой зүйл, хэсгүүд.
            </p>
          </div>
          {data && (
            <span className="tabular self-start shrink-0 text-[13px] font-medium px-2.5 py-0.5 rounded-full bg-card border border-line text-muted">
              1 нэгж = {grouped(data.mntPerUnit)} ₮
            </span>
          )}
        </div>

        {data && (
          <p className={'rounded-xl border px-3 py-2.5 text-[14px] leading-[1.55] '
            + (estimated || all.length === 0 ? 'border-amber/30 bg-amber-tint' : 'border-line bg-card text-muted')}
             data-testid="fines-note">
            {data.gated
              ? all.length === 0
                ? 'Эрх бүхий албан тушаалтан хянаж баталгаажуулсан дүн одоогоор алга. Заалтын бичвэрийг уншина уу. '
                : 'Зөвхөн эрх бүхий албан тушаалтан хянаж баталгаажуулсан дүнг харуулж байна. '
              : 'Дүнг хуулийн бичвэрээс автоматаар уншиж тооцоолсон бөгөөд албан ёсоор хянагдаагүй. '}
            Эцсийн хэмжээг эрх бүхий албан тушаалтан, эсхүл шүүх тогтооно.
            {url && (
              <> <a href={url} target="_blank" rel="noopener noreferrer"
                    className="inline-flex items-center gap-0.5 font-medium underline underline-offset-2">
                Хуулийн бичвэр <ExternalIcon className="w-3 h-3" />
              </a></>
            )}
          </p>
        )}

        <SearchField label="Торгуулиас хайх" placeholder="Зөрчил, түлхүүр үгээр хайх…" value={query} onChange={setQuery} />
        <Filter label="Зүйл" all="Бүх зүйл" value={article} onChange={setArticle}
                options={options} />

        {data ? (
          <>
            <p className="tabular text-[13px] text-muted px-0.5" aria-live="polite">
              {needle || article ? `Олдсон хэсэг: ${count}` : `Нийт хэсэг: ${count}`}
            </p>
            {shown.length === 0 ? (
              <div className="bg-card border border-line rounded-card"><Nothing>Тохирох заалт олдсонгүй.</Nothing></div>
            ) : shown.map(a => (
              <section key={a.key} className="bg-card border border-line rounded-card overflow-hidden" aria-label={a.title}>
                <h3 className="px-4 py-2.5 text-[14px] font-semibold text-muted bg-surface border-b border-line">{a.title}</h3>
                <ul className="divide-y divide-line">
                  {a.parts.map(p => (
                    <PartRow key={p.part ?? 'none'} article={a.article} part={p} gated={data.gated} query={deferred} />
                  ))}
                </ul>
              </section>
            ))}
          </>
        ) : (
          <div className="bg-card border border-line rounded-card">
            {failed ? <ReadFailed onRetry={retry} /> : <Loading />}
          </div>
        )}
      </div>
    </section>
  );
}

/**
 * One part: its number, the line that matched (else its first line) and the
 * amount for a person, opening to the whole text and every sanction in it.
 */
function PartRow({ article, part, gated, query }: {
  article: string; part: FinePart & { sanctions: Sanction[] }; gated: boolean; query: string;
}) {
  const text = part.text ?? '';
  const preview = text ? previewLine(text, query) : 'Энэ хэсгийн бичвэрийг хуулийн эх бичвэрээс үзнэ үү.';
  const first = text.split('\n')[0];
  const rest = preview === first ? text.slice(first.length).replace(/^\n/, '') : text;
  const fine = partFine(part.sanctions);
  const code = part.part ? `${article}.${part.part}` : article;

  return (
    <li>
      <details className="group disclose" data-testid="fine">
        <summary className="flex items-start gap-3 px-4 py-3 cursor-pointer list-none [&::-webkit-details-marker]:hidden hover:bg-surface/60 transition-colors">
          <span className="tabular shrink-0 mt-px text-[13px] font-bold px-1.5 py-0.5 rounded bg-tint text-accent">{code}</span>
          {/* On a phone the amount goes under the text, which keeps the full width; beside it from sm up. */}
          <span className="flex-1 min-w-0 flex flex-col gap-1 sm:flex-row sm:items-start sm:gap-3">
            <span className="min-w-0 sm:flex-1 text-[15px] leading-[1.55] line-clamp-2 group-open:line-clamp-none break-words">
              <Preview line={withoutNumber(preview, part.part)} query={query} />
            </span>
            <span className="sm:shrink-0 sm:text-right">
              {fine ? (
                <span className="flex flex-wrap items-baseline gap-x-2 sm:block">
                  <span className="tabular sm:block text-[16px] font-bold leading-snug">{fine.amount}</span>
                  <span className="sm:block text-[13px] text-muted leading-snug">
                    {[fine.subject, fine.verified ? null : 'Тооцоолсон'].filter(Boolean).join(' · ')}
                  </span>
                </span>
              ) : (
                <span className="block text-[13px] text-muted leading-snug sm:max-w-[7rem]">
                  {gated ? 'Баталгаажаагүй' : 'Дүнг бичвэрээс үзнэ үү'}
                </span>
              )}
            </span>
          </span>
          <ChevronIcon className="w-4 h-4 text-muted shrink-0 mt-0.5 transition-transform duration-150 group-open:duration-200 ease-out group-open:rotate-180" />
        </summary>
        <div className="px-4 pb-3.5 pl-[3.9rem] space-y-2.5">
          {rest && (
            <p className="-mt-1 text-[15px] leading-[1.65] whitespace-pre-line break-words">
              <Marked text={rest} query={query} />
            </p>
          )}
          {part.sanctions.length > 0 && (
            <ul className="rounded-xl border border-line divide-y divide-line overflow-hidden" aria-label="Шийтгэл">
              {part.sanctions.map((s, i) => <SanctionRow key={i} article={article} sanction={s} />)}
            </ul>
          )}
        </div>
      </details>
    </li>
  );
}

function SanctionRow({ article, sanction }: { article: string; sanction: Sanction }) {
  const subject = subjectLabel(sanction.subject) ?? 'Хамаарах этгээдийг заалтаас үзнэ үү';
  const licence = licenceTerm(sanction);
  const detention = detentionTerm(sanction);
  return (
    <li className="px-3 py-2 text-[14px] leading-[1.5] space-y-0.5" data-testid="sanction">
      <div className="flex items-baseline justify-between gap-3">
        <span className="min-w-0">
          <span className="font-medium">{subject}</span>
          {sanction.part && <span className="tabular text-muted"> · {article}.{sanction.part}</span>}
        </span>
        <span className="tabular shrink-0 text-right">
          <strong className="font-bold">{grouped(sanction.mnt)} ₮</strong>
          <span className="text-muted"> ({grouped(sanction.units)} нэгж)</span>
        </span>
      </div>
      {licence && <p><span className="text-muted">Жолоодох эрх хасах: </span>{licence}</p>}
      {detention && <p><span className="text-muted">Эсхүл баривчлах: </span>{detention}</p>}
      {sanction.confiscation && <p className="text-muted">Хураах шийтгэлтэй: юуг хураахыг заалтаас үзнэ үү.</p>}
      <p className="text-[13px] text-muted">{sanction.verified ? 'Баталгаажуулсан' : 'Тооцоолсон, хянагдаагүй'}</p>
    </li>
  );
}
