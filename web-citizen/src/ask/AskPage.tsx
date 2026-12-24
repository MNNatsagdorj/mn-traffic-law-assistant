import { useEffect, useState, type ReactNode } from 'react';
import { AlertIcon, ClockIcon, DocIcon, NoEntryIcon } from '../ui/icons';
import { useAsk } from './AskContext';
import { Composer } from './Composer';
import { TurnView } from './TurnView';

/** Questions people actually arrive with. Tapping one asks it as written. */
const EXAMPLES: { text: string; icon: ReactNode }[] = [
  { text: 'Сая зам тээврийн осол гарлаа, одоо яах ёстой вэ?', icon: <AlertIcon className="w-4 h-4 text-danger shrink-0" /> },
  { text: 'Улаан гэрлээр гарсан бол ямар торгуультай вэ?', icon: <DocIcon className="w-4 h-4 text-amber shrink-0" /> },
  { text: 'Согтуугаар жолоо барьсан бол ямар хариуцлага хүлээх вэ?', icon: <NoEntryIcon className="w-4 h-4 text-ink shrink-0" /> },
  { text: 'Торгуулийн шийтгэлд гомдол гаргах хугацаа хэд вэ?', icon: <ClockIcon className="w-4 h-4 text-accent shrink-0" /> },
];

/** Whether the first page has been shown since the site was loaded. */
let introShown = false;

/** Асуух: the first page with its large field, then the thread with a docked one. */
export function AskPage() {
  const { turns, busy, submit } = useAsk();
  // The first page arrives once per visit; coming back to the tab, it is just there.
  const [intro] = useState(() => !introShown);
  const landing = turns.length === 0;
  useEffect(() => { if (landing) introShown = true; }, [landing]);
  const step = (n: number) => (intro ? `intro-${n}` : '');

  if (turns.length === 0) {
    return (
      <section className="flex-1 overflow-y-auto px-4 sm:px-6 py-5">
        <div className="max-w-[600px] mx-auto pt-4 sm:pt-10 pb-6 flex flex-col gap-6">
          <div className={'space-y-1.5 text-center sm:text-left ' + step(1)}>
            <h2 className="text-[24px] sm:text-[28px] font-bold tracking-[-0.025em] leading-tight">Ямар нөхцөлд орсон бэ?</h2>
            <p className="text-[16px] sm:text-[16px] text-muted leading-relaxed">
              Осол, торгууль эсвэл маргаантай нөхцөл байдлаа чөлөөтэй бичээрэй. Холбогдох хуулийн заалт,
              боломжит сонголт, хугацааг эх заалттай нь тайлбарлана.
            </p>
          </div>

          <div className={'space-y-2 ' + step(2)}>
            <Composer variant="landing" busy={busy} onSubmit={submit} />
            <p className="text-[13px] text-muted leading-snug px-0.5">
              Нэр, регистрийн дугаар, улсын дугаараа бичих шаардлагагүй.
            </p>
          </div>

          <div className={'space-y-2 ' + step(3)}>
            <p className="text-[13px] font-medium text-muted px-0.5">Түгээмэл нөхцөл байдал</p>
            <div className="grid grid-cols-1 sm:grid-cols-2 gap-2">
              {EXAMPLES.map(example => (
                <button
                  key={example.text}
                  type="button"
                  onClick={() => submit(example.text)}
                  className="flex items-center gap-2.5 min-h-11 px-3.5 py-3 rounded-xl bg-card border border-line hover:border-accent/50 text-left press"
                >
                  {example.icon}
                  <span className="text-[15px] font-medium leading-snug">{example.text}</span>
                </button>
              ))}
            </div>
          </div>

          <p className={'text-[14px] text-muted leading-[1.55] px-0.5 ' + step(4)}>
            Хүн гэмтсэн, аюултай нөхцөл үүссэн бол эхлээд{' '}
            <a href="tel:102" className="tabular font-semibold text-ink underline underline-offset-2">102</a> (цагдаа),{' '}
            <a href="tel:103" className="tabular font-semibold text-ink underline underline-offset-2">103</a> (түргэн
            тусламж) руу залгаарай.
          </p>
        </div>
      </section>
    );
  }

  return (
    <section className="flex-1 flex flex-col min-h-0">
      <div className="flex-1 overflow-y-auto px-4 sm:px-6 py-5">
        <div className="max-w-[660px] mx-auto space-y-6 pb-4">
          {turns.map(turn => <TurnView key={turn.id} turn={turn} />)}
        </div>
      </div>
      <div className="px-4 sm:px-6 pt-3 pb-2.5 bg-card border-t border-line shrink-0">
        <div className="max-w-[660px] mx-auto">
          <Composer variant="dock" busy={busy} onSubmit={submit} />
        </div>
      </div>
    </section>
  );
}
