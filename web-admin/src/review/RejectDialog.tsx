import { useEffect, useRef, useState } from 'react';

/**
 * Asks what is wrong before a reject. Cancel (or Esc) rejects nothing; the
 * reason may be left empty. Replaces the browser prompt() of the old desk.
 * It appears at once, without the entrance of the other dialogs: the 2 key
 * opens it many times a day, and a reviewer should never wait for it.
 */
export function RejectDialog({ onReject, onCancel }: { onReject(reason: string): void; onCancel(): void }) {
  const [reason, setReason] = useState('');
  const input = useRef<HTMLTextAreaElement>(null);
  useEffect(() => { input.current?.focus(); }, []);

  return (
    <div className="fixed inset-0 z-50 bg-black/40 flex items-center justify-center p-4"
         onKeyDown={e => { if (e.key === 'Escape') { e.preventDefault(); onCancel(); } }}>
      <form role="dialog" aria-modal="true" aria-labelledby="reject-title"
            className="w-full max-w-md bg-card border border-line rounded-card p-5 shadow-xl"
            onSubmit={e => { e.preventDefault(); onReject(reason); }}>
        <h2 id="reject-title" className="text-[15px] font-semibold mb-1">Юу буруу байна вэ?</h2>
        <p className="text-[12.5px] text-muted mb-3">Заавал биш. Дараагийн шалгагч энэ тайлбарыг түүхээс харна.</p>
        <textarea ref={input} value={reason} onChange={e => setReason(e.target.value)} rows={3} maxLength={1000}
                  aria-label="Татгалзах шалтгаан"
                  onKeyDown={e => { if (e.key === 'Enter' && (e.ctrlKey || e.metaKey)) { e.preventDefault(); onReject(reason); } }}
                  className="w-full bg-surface border border-field rounded-lg px-3 py-2 text-[14px] resize-y" />
        <div className="mt-4 flex justify-end gap-2">
          <button type="button" onClick={onCancel}
                  className="h-9 px-3.5 rounded-lg border border-line text-[13px] font-medium hover:bg-elevated">
            Болих
          </button>
          <button type="submit"
                  className="h-9 px-3.5 rounded-lg border border-reject text-reject text-[13px] font-semibold hover:bg-warn-bg">
            Татгалзах
          </button>
        </div>
      </form>
    </div>
  );
}
