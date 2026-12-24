// Every time a question was opened: who, when, which one, and the reason they
// gave. Written by the database before the question is handed over; nobody
// can change or remove a line, from this site or the backend.
import { useCallback } from 'react';
import * as api from '../api/client';
import { when } from '../lib/events';
import { Alert, BUTTON } from './AdminLayout';
import { PAGE, usePaged } from './usePaged';

export function AccessLogPage() {
  const fetchPage = useCallback((before: number | undefined) => api.accessLog({ before, limit: PAGE }), []);
  const { rows, more, error, loading, loadMore } = usePaged(fetchPage);
  return (
    <>
      <Alert>{error}</Alert>
      <section aria-label="Үзсэн тэмдэглэл" className="w-full max-w-[110ch] mx-auto p-4 sm:p-6">
        <h2 className="text-[13px] font-semibold text-muted m-0 mb-1">Асуулт үзсэн тэмдэглэл</h2>
        <p className="m-0 mb-3 text-[12px] text-muted">
          Асуулт бүрийг нээхэд хэн, хэзээ, ямар шалтгаанаар үзсэн нь энд бичигдэнэ. Засах, устгах боломжгүй.
        </p>
        <div className="bg-card border border-line rounded-card overflow-x-auto">
          <table className="w-full text-[13.5px] border-collapse">
            <thead>
              <tr className="text-left text-[12.5px] text-muted border-b border-line">
                <th className="font-medium px-4 py-2.5">Хэзээ</th>
                <th className="font-medium px-4 py-2.5">Хэн</th>
                <th className="font-medium px-4 py-2.5">Асуулт</th>
                <th className="font-medium px-4 py-2.5">Шалтгаан</th>
              </tr>
            </thead>
            <tbody>
              {rows.map(a => (
                <tr key={a.id} className="border-b border-line/70 last:border-0 align-top">
                  <td className="px-4 py-2.5 tabular whitespace-nowrap text-[12.5px]">{when(a.at)}</td>
                  <td className="px-4 py-2.5 whitespace-nowrap">{a.actorName ?? a.actor} <span className="text-muted">({a.actor})</span></td>
                  <td className="px-4 py-2.5 tabular">#{a.qaLogId}</td>
                  <td className="px-4 py-2.5">{a.reason}</td>
                </tr>
              ))}
              {!rows.length && (
                <tr><td colSpan={4} className="px-4 py-3 text-muted">{loading ? 'Ачаалж байна…' : error ?? 'Бичлэг байхгүй байна.'}</td></tr>
              )}
            </tbody>
          </table>
        </div>
        {more && <button type="button" onClick={() => void loadMore()} disabled={loading} className={BUTTON + ' mt-3.5'}>Цааш</button>}
      </section>
    </>
  );
}
