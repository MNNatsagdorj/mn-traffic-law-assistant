import { useEffect, useRef, type FormEvent, type ReactNode } from 'react';
import { SwapText } from './SwapText';

/**
 * A modal form: Esc or Болих cancels. Keys pressed inside go no further, so
 * the desk's number keys stay quiet while a dialog is open.
 */
export function Dialog({ title, description, children, submitLabel, busy, error, danger, onSubmit, onCancel,
                         wide }: {
  title: string;
  description?: ReactNode;
  children?: ReactNode;
  /** no submit button when null: a dialog that only shows something */
  submitLabel: string | null;
  busy?: boolean;
  error?: string | null;
  danger?: boolean;
  wide?: boolean;
  onSubmit?(): void;
  onCancel(): void;
}) {
  const form = useRef<HTMLFormElement>(null);
  useEffect(() => {
    form.current?.querySelector<HTMLElement>('input, textarea, select, button[type="submit"]')?.focus();
  }, []);
  const submit = (e: FormEvent) => {
    e.preventDefault();
    if (!busy) onSubmit?.();
  };
  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center p-4"
         onKeyDown={e => {
           e.stopPropagation();
           if (e.key === 'Escape') { e.preventDefault(); onCancel(); }
         }}>
      {/* The backdrop is the panel's sibling, so its fade does not also fade the panel. */}
      <div aria-hidden className="modal-backdrop absolute inset-0 bg-black/40" />
      <form ref={form} role="dialog" aria-modal="true" aria-label={title} onSubmit={submit}
            className={'modal relative w-full bg-card border border-line rounded-card p-5 shadow-xl max-h-[90vh] overflow-y-auto '
              + (wide ? 'max-w-2xl' : 'max-w-md')}>
        <h2 className="text-[15px] font-semibold mb-1">{title}</h2>
        {description && <div className="text-[12.5px] text-muted mb-3 leading-relaxed">{description}</div>}
        {error && (
          <p role="alert" className="alert-in m-0 mb-3 px-3 py-2 rounded-lg bg-warn-bg text-reject text-[13px]">{error}</p>
        )}
        <div className="flex flex-col gap-3">{children}</div>
        <div className="mt-4 flex justify-end gap-2">
          <button type="button" onClick={onCancel}
                  className="h-9 px-3.5 rounded-lg border border-line text-[13px] font-medium hover:bg-elevated press">
            {submitLabel === null ? 'Хаах' : 'Болих'}
          </button>
          {submitLabel !== null && (
            <button type="submit" disabled={busy}
                    className={'h-9 px-3.5 rounded-lg text-[13px] font-semibold disabled:opacity-60 press '
                      + (danger ? 'border border-reject text-reject hover:bg-warn-bg'
                                : 'bg-primary text-white hover:opacity-90')}>
              <SwapText text={submitLabel} />
            </button>
          )}
        </div>
      </form>
    </div>
  );
}

export const FIELD = 'w-full h-10 bg-surface border border-field rounded-lg px-3 text-[14px]';

export function Field({ label, hint, children }: { label: string; hint?: string; children: ReactNode }) {
  return (
    <label className="flex flex-col gap-1.5 text-[12.5px] font-medium text-muted">
      {label}
      {children}
      {hint && <span className="text-[12.5px] font-normal">{hint}</span>}
    </label>
  );
}
