import { useRef, useState, type KeyboardEvent } from 'react';
import { MAX_QUESTION_CHARS } from '../api/chat';
import { ArrowIcon } from '../ui/icons';

/** Enter sends where there is a keyboard; on a phone Enter is a new line and the button sends. */
function enterSends(): boolean {
  return typeof matchMedia !== 'function' || !matchMedia('(pointer: coarse)').matches;
}

/**
 * Where a question is written: the large field of the first page ("landing")
 * or the docked one under the thread ("dock"). The text is cleared only when
 * the question was taken, so a refused one is not lost.
 */
export function Composer({ variant, busy, onSubmit }: {
  variant: 'landing' | 'dock';
  busy: boolean;
  onSubmit: (text: string) => boolean;
}) {
  const [text, setText] = useState('');
  const field = useRef<HTMLTextAreaElement>(null);
  // The server strips the text before it counts.
  const length = text.trim().length;
  const over = length > MAX_QUESTION_CHARS;
  const near = length > MAX_QUESTION_CHARS - 200;
  const ready = length > 0 && !over && !busy;

  const grow = () => {
    const el = field.current;
    if (!el || variant !== 'dock') return;
    el.style.height = 'auto';
    el.style.height = Math.min(el.scrollHeight, 132) + 'px';
  };
  const send = () => {
    if (!ready || !onSubmit(text)) return;
    setText('');
    if (field.current) field.current.style.height = '';
  };
  const onKeyDown = (e: KeyboardEvent<HTMLTextAreaElement>) => {
    if (e.key === 'Enter' && !e.shiftKey && !e.nativeEvent.isComposing && enterSends()) {
      e.preventDefault();
      send();
    }
  };
  const count = near && (
    <span className={'tabular text-[11.5px] ' + (over ? 'text-danger font-semibold' : 'text-muted')}>
      {length} / {MAX_QUESTION_CHARS}
    </span>
  );
  const tooLong = over && (
    <p role="alert" className="text-[12px] text-danger">
      Асуулт хэт урт байна. {MAX_QUESTION_CHARS} тэмдэгтэд багтаан товчилно уу.
    </p>
  );

  if (variant === 'landing') {
    return (
      <div className="space-y-2">
        <div className="bg-card border border-line rounded-card focus-within:border-accent transition-colors overflow-hidden">
          <textarea
            ref={field}
            rows={3}
            value={text}
            onChange={e => setText(e.target.value)}
            onKeyDown={onKeyDown}
            aria-label="Нөхцөл байдлаа бичих"
            aria-invalid={over || undefined}
            placeholder="Жишээ нь: Уулзвар дээр бага зэргийн осол гарлаа, одоо яах вэ?"
            className="w-full bg-transparent px-4 pt-4 pb-2 text-[16px] sm:text-[14.5px] leading-[1.55] text-ink placeholder:text-muted/75 focus:outline-none resize-none"
          />
          <div className="px-3.5 pb-3 pt-1 flex items-center justify-between gap-3">
            <div className="min-w-0">{count}</div>
            <button
              type="button"
              onClick={send}
              disabled={!ready}
              className="inline-flex items-center gap-1.5 h-9 px-3.5 rounded-lg bg-primary text-white text-[13px] font-semibold hover:opacity-90 active:scale-[0.98] transition disabled:opacity-45 disabled:pointer-events-none shrink-0"
            >
              <span>Асуух</span>
              <ArrowIcon className="w-3.5 h-3.5" />
            </button>
          </div>
        </div>
        {tooLong}
      </div>
    );
  }

  return (
    <div className="space-y-1.5">
      <div className="flex items-end gap-2 bg-surface border border-line rounded-xl pl-3.5 pr-1.5 py-1.5 focus-within:border-accent transition-colors">
        <textarea
          ref={field}
          rows={1}
          value={text}
          onChange={e => { setText(e.target.value); grow(); }}
          onKeyDown={onKeyDown}
          aria-label="Асуулт"
          aria-invalid={over || undefined}
          placeholder={busy ? 'Хариулт бэлтгэж байна…' : 'Өөр асуулт байна уу?'}
          className="flex-1 min-w-0 bg-transparent py-1.5 text-[16px] sm:text-[14px] leading-[1.45] text-ink placeholder:text-muted/75 focus:outline-none resize-none"
        />
        <button
          type="button"
          onClick={send}
          disabled={!ready}
          aria-label="Илгээх"
          className="w-8 h-8 rounded-lg bg-primary text-white flex items-center justify-center hover:opacity-90 active:scale-[0.97] transition disabled:opacity-45 disabled:pointer-events-none shrink-0"
        >
          <ArrowIcon className="w-4 h-4" />
        </button>
      </div>
      <div className="flex items-start justify-between gap-3 px-0.5">
        {tooLong || (
          <p className="text-[11.5px] text-muted leading-snug">
            Асуулт бүрд тусад нь хариулна: нөхцөл байдлаа бүтнээр нь бичээрэй.
          </p>
        )}
        {count}
      </div>
    </div>
  );
}
