import type { Offer } from '../api/chat';
import { ArrowIcon, ShieldIcon } from '../ui/icons';

/**
 * The question of a reviewed answer near the one asked (FaqService.Offered).
 * Near is not the same: letting a drunk person drive is as near to "caught
 * driving drunk" as most of its paraphrases (README item 44), and nothing the
 * backend has tells them apart. The reader does: taking it shows its answer
 * at once, and stops the answer being written; leaving it, the model's comes.
 *
 * @param writing the model's answer to the question is still being written
 * @param disabled another question is in progress
 */
export function OfferCard({ offer, writing, disabled, onTake }: {
  offer: Offer; writing: boolean; disabled: boolean; onTake: () => void;
}) {
  return (
    <section aria-label="Хянагдсан хариулттай асуулт" data-testid="offer"
             className="bg-card border border-line rounded-card p-4 space-y-2.5">
      <div className="flex items-center gap-2">
        <span className="w-5 h-5 rounded-md bg-tint text-accent flex items-center justify-center shrink-0">
          <ShieldIcon className="w-3 h-3" />
        </span>
        <h3 className="text-[13px] font-semibold text-muted">Хянагдсан хариулттай асуулт</h3>
      </div>
      <p className="text-[14px] leading-[1.5] text-muted">Таны асуулт үүнтэй ижил бол дарна уу:</p>
      <button
        type="button"
        onClick={onTake}
        disabled={disabled}
        className="w-full min-h-11 flex items-center gap-2.5 text-left px-3.5 py-2.5 rounded-xl border border-line bg-surface text-[15px] font-medium leading-snug hover:border-accent/50 press disabled:opacity-50"
      >
        <span className="flex-1 min-w-0 break-words">{offer.question}</span>
        <ArrowIcon className="w-4 h-4 text-accent shrink-0" />
      </button>
      <p className="text-[13px] leading-[1.5] text-muted">
        {writing
          ? 'Хянагдсан хариулт шууд гарч, бичиж буй хариулт зогсоно.'
          : 'Хянагдсан хариулт доор гарна.'}
      </p>
    </section>
  );
}
