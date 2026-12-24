import { useDeferredValue, useMemo, useState } from 'react';
import { rules, type Clause } from '../api/chat';
import { useLaws } from '../laws/LawsContext';
import { dayOf, safeUrl } from '../lib/format';
import { ChevronIcon, ExternalIcon } from '../ui/icons';
import { Filter, fold, Loading, Marked, Nothing, Preview, previewLine, ReadFailed, SearchField, withoutNumber } from './Find';
import { useRead } from './useRead';

/**
 * "Арван хоёр. Тээврийн хэрэгслийн хурд", first clause "12.1" → badge "12",
 * label "Тээврийн хэрэгслийн хурд": the filter shows the chapter's number as
 * the rows do. A heading not of that shape is shown whole.
 */
function chapterChoice(heading: string, firstArticle: string | undefined) {
  const number = firstArticle?.match(/^(\d+)\./)?.[1];
  const at = heading.indexOf('. ');
  if (!number || at <= 0 || at > 30) return { value: heading, label: heading };
  return { value: heading, label: heading.slice(at + 2), badge: number };
}

/**
 * Дүрэм: Замын хөдөлгөөний дүрэм in full, chapter by chapter, searchable.
 * Every word is the rules' own as stored from legalinfo.mn; nothing is
 * summarised, so a clause opens to its whole text.
 */
export function RulesPage() {
  const { data, failed, retry } = useRead(rules);
  const { byId } = useLaws();
  const [query, setQuery] = useState('');
  const [chapter, setChapter] = useState('');
  const deferred = useDeferredValue(query);

  const chapters = useMemo(() => (data?.chapters ?? []).map(c => ({
    heading: c.heading ?? '',
    clauses: (c.clauses ?? []).filter((cl): cl is Clause & { article: string; text: string } =>
      typeof cl.article === 'string' && typeof cl.text === 'string')
      .map(cl => ({ ...cl, folded: fold(cl.text) })),
  })), [data]);
  const options = useMemo(() => chapters.map(c => chapterChoice(c.heading, c.clauses[0]?.article)), [chapters]);

  const needle = fold(deferred);
  const shown = chapters
    .filter(c => !chapter || c.heading === chapter)
    .map(c => ({ ...c, clauses: needle ? c.clauses.filter(cl => cl.folded.includes(needle)) : c.clauses }))
    .filter(c => c.clauses.length > 0);
  const count = shown.reduce((n, c) => n + c.clauses.length, 0);

  const law = data?.lawId ? byId.get(data.lawId) : undefined;
  const url = safeUrl(law?.sourceUrl);
  const day = dayOf(law?.fetchedAt);

  return (
    <section className="flex-1 overflow-y-auto px-4 sm:px-6 py-5">
      <div className="max-w-[720px] mx-auto space-y-3 pb-6">
        {/* On a phone the link goes under the text, so the title keeps one line. */}
        <div className="flex flex-col gap-2 sm:flex-row sm:items-start sm:justify-between sm:gap-3 px-0.5">
          <div className="min-w-0">
            <h2 className="text-[22px] font-bold tracking-[-0.02em]">Замын хөдөлгөөний дүрэм</h2>
            <p className="text-[14px] text-muted leading-snug">
              Дүрмийн бичвэр бүтнээрээ, бүлгээр нь.{day && <> Бичвэрийг {day}-нд авсан.</>}
            </p>
          </div>
          {url && (
            <a href={url} target="_blank" rel="noopener noreferrer"
               className="self-start shrink-0 inline-flex items-center gap-1 h-11 px-3.5 rounded-full border border-line bg-card text-[13px] font-medium text-muted hover:text-ink press">
              legalinfo.mn <ExternalIcon className="w-3.5 h-3.5" />
            </a>
          )}
        </div>

        <SearchField label="Дүрмээс хайх" placeholder="Үг, заалтын дугаараар хайх…" value={query} onChange={setQuery} />
        <Filter label="Бүлэг" all="Бүх бүлэг" value={chapter} onChange={setChapter}
                options={options} />

        {data ? (
          <>
            <p className="tabular text-[13px] text-muted px-0.5" aria-live="polite">
              {needle || chapter ? `Олдсон заалт: ${count}` : `Нийт заалт: ${count}`}
            </p>
            {shown.length === 0 ? (
              <div className="bg-card border border-line rounded-card"><Nothing>Тохирох заалт олдсонгүй.</Nothing></div>
            ) : shown.map(c => (
              <section key={c.heading} className="bg-card border border-line rounded-card overflow-hidden" aria-label={c.heading}>
                <h3 className="px-4 py-2.5 text-[14px] font-semibold text-muted bg-surface border-b border-line">{c.heading}</h3>
                <ul className="divide-y divide-line">
                  {c.clauses.map(cl => <ClauseRow key={cl.article} article={cl.article} text={cl.text} query={deferred} />)}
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
 * One clause: its number and the line that matched the search (else its
 * first line), opening to the whole text. The opened text does not repeat
 * the line already shown.
 */
function ClauseRow({ article, text, query }: { article: string; text: string; query: string }) {
  const preview = previewLine(text, query);
  const first = text.split('\n')[0];
  const rest = preview === first ? text.slice(first.length).replace(/^\n/, '') : text;
  return (
    <li>
      <details className="group disclose" data-testid="clause">
        <summary className="flex items-start gap-3 px-4 py-3 cursor-pointer list-none [&::-webkit-details-marker]:hidden hover:bg-surface/60 transition-colors">
          <span className="tabular shrink-0 mt-px text-[13px] font-bold px-1.5 py-0.5 rounded bg-tint text-accent">{article}</span>
          <span className="flex-1 min-w-0 text-[15px] leading-[1.55] line-clamp-2 group-open:line-clamp-none break-words">
            <Preview line={withoutNumber(preview, article)} query={query} />
          </span>
          <ChevronIcon className="w-4 h-4 text-muted shrink-0 mt-0.5 transition-transform duration-150 group-open:duration-200 ease-out group-open:rotate-180" />
        </summary>
        {rest && (
          <p className="px-4 pb-3.5 pl-[3.9rem] -mt-1 text-[15px] leading-[1.65] whitespace-pre-line break-words">
            <Marked text={rest} query={query} />
          </p>
        )}
      </details>
    </li>
  );
}
