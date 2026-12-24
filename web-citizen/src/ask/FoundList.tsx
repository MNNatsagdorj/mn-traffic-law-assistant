import type { Hit } from '../api/chat';
import { useLaws } from '../laws/LawsContext';
import { chunkLabel, safeUrl } from '../lib/format';
import { ChevronIcon, DocIcon, ExternalIcon } from '../ui/icons';

/**
 * The text of a hit as a reader reads it: the backend keeps the chapter and
 * article it belongs to on a first line ("Гурав. Жолоочийн үүрэг > 3.5") for
 * the search; the label above already says where it is.
 */
export function hitBody(text: string): string {
  return text.replace(/^[^\n]* > [^\n]*\n/, '').trim();
}

/**
 * What the backend's search with the question found: the law's own text,
 * shown as soon as it comes, before the answer exists, and kept under it.
 * Nothing here is the model's. It is a search, not an answer, and it says so.
 *
 * @param others under an answer: the provisions it does not cite
 * @param waiting the answer is still being written
 */
export function FoundList({ hits, others = false, waiting = false, className }: {
  hits: Hit[]; others?: boolean; waiting?: boolean; className?: string;
}) {
  const title = others ? 'Хайлтаар олдсон бусад заалтууд' : 'Хайлтаар олдсон заалтууд';
  return (
    <section aria-label={title} data-testid="found"
             className={'bg-card border border-line rounded-card overflow-hidden' + (className ? ` ${className}` : '')}>
      <div className="px-4 pt-3.5 pb-3 space-y-1">
        <div className="flex items-center gap-2">
          <span className="w-5 h-5 rounded-md bg-tint text-accent flex items-center justify-center shrink-0">
            <DocIcon className="w-3 h-3" />
          </span>
          <h3 className="text-[13px] font-semibold text-muted">{title}</h3>
        </div>
        <p className="text-[14px] leading-[1.5] text-muted">
          {waiting && 'Хариулт бэлэн болтол уншиж болно. '}
          Асуултаар тань хайж олсон хуулийн заалтууд. Энэ нь хариулт биш: танд хамаарах эсэхийг уншиж шалгана уу.
        </p>
      </div>
      <div className="border-t border-line divide-y divide-line">
        {hits.map(hit => <FoundRow key={hit.chunkId} hit={hit} />)}
      </div>
    </section>
  );
}

function FoundRow({ hit }: { hit: Hit }) {
  const { byId } = useLaws();
  const label = chunkLabel(hit.chunkId, byId) ?? hit.citation;
  const body = hitBody(hit.text);
  const url = safeUrl(byId.get(hit.lawId)?.sourceUrl);
  return (
    <details className="group disclose" data-testid="found-provision">
      <summary className="flex items-center gap-2.5 min-h-11 px-4 py-3 cursor-pointer list-none [&::-webkit-details-marker]:hidden hover:bg-surface transition-colors">
        <span className="flex-1 min-w-0">
          <span className="block text-[15px] font-medium leading-snug break-words">{label}</span>
          <span className="block text-[14px] leading-snug text-muted line-clamp-2 break-words group-open:hidden">{body}</span>
        </span>
        <ChevronIcon className="w-4 h-4 text-muted shrink-0 transition-transform duration-150 group-open:duration-200 ease-out group-open:rotate-180" />
      </summary>
      <div className="px-4 pb-3 pt-0.5 space-y-2">
        <blockquote className="border-l-2 border-accent/50 pl-3 text-[15px] leading-[1.6] whitespace-pre-line break-words">
          {body}
        </blockquote>
        {url && (
          <a href={url} target="_blank" rel="noopener noreferrer"
             className="inline-flex items-center gap-1.5 min-h-11 text-[14px] font-medium text-accent underline underline-offset-2">
            Хуулийн бүрэн эхийг legalinfo.mn сайтаас унших
            <ExternalIcon className="w-3.5 h-3.5" />
          </a>
        )}
      </div>
    </details>
  );
}
