// Every change to every account, newest first: who changed what, and whether
// it was made from this site or directly in the database.
import { useCallback, useState } from 'react';
import * as api from '../api/client';
import { when } from '../lib/events';
import { roleLabel } from '../lib/roles';
import { Alert, BUTTON } from './AdminLayout';
import { PAGE, usePaged } from './usePaged';

const EVENT: Record<string, string> = {
  created: 'Бүртгэл үүсгэсэн',
  renamed: 'Нэр өөрчилсөн',
  role_changed: 'Эрх өөрчилсөн',
  password_changed: 'Нууц үг сольсон',
  disabled: 'Идэвхгүй болгосон',
  enabled: 'Идэвхжүүлсэн',
  second_factor_set: 'Хоёр дахь алхам тохируулсан',
  second_factor_reset: 'Хоёр дахь алхмыг шинэчилсэн',
  deleted: 'Устгасан',
};

export function detailOf(e: api.AccountEvent): string {
  const d = e.detail ?? {};
  switch (e.event) {
    case 'created': return [roleLabel(d.role), d.display_name].filter(Boolean).join(' · ');
    case 'renamed': return `${d.from} → ${d.to}`;
    case 'role_changed': return `${roleLabel(d.from)} → ${roleLabel(d.to)}`;
    case 'deleted': return roleLabel(d.role);
    default: return '';
  }
}

export function AccountEventsPage() {
  const [username, setUsername] = useState('');
  const [filter, setFilter] = useState('');
  const fetchPage = useCallback(
    (before: number | undefined) => api.accountEvents({ username: filter || undefined, before, limit: PAGE }),
    [filter]);
  const { rows, more, error, loading, loadMore } = usePaged(fetchPage);

  return (
    <>
      <Alert>{error}</Alert>
      <section aria-label="Бүртгэлийн түүх" className="w-full max-w-[110ch] mx-auto p-4 sm:p-6">
        <form className="flex items-center gap-3 mb-3" onSubmit={e => { e.preventDefault(); setFilter(username.trim().toLowerCase()); }}>
          <h2 className="text-[13px] font-semibold text-muted m-0">Бүртгэлийн түүх</h2>
          <input aria-label="Нэвтрэх нэрээр шүүх" placeholder="Нэвтрэх нэр" value={username}
                 onChange={e => setUsername(e.target.value)} autoCapitalize="none" spellCheck={false}
                 className="ml-auto h-8 w-40 px-2.5 rounded-lg border border-line bg-surface text-[13px]" />
          <button type="submit" className={BUTTON}>Шүүх</button>
        </form>
        <ol className="bg-card border border-line rounded-card px-5 py-1 m-0 list-none">
          {rows.map(e => (
            <li key={e.id} className="py-2.5 border-b border-line/70 last:border-0 text-[13.5px]">
              <div className="flex flex-wrap items-baseline gap-x-2">
                <span className="tabular text-muted text-[12px]">{when(e.at)}</span>
                <span className="font-mono text-[12.5px]">{e.username}</span>
                <span className="font-medium">{EVENT[e.event ?? ''] ?? e.event}</span>
                <span className={'text-[12px] ' + (e.source === 'db' ? 'text-qa' : 'text-muted')}>
                  {e.source === 'db' ? `өгөгдлийн сангаас шууд (${e.actor})` : `${e.actorName ?? e.actor} (${e.actor})`}
                </span>
              </div>
              {detailOf(e) && <div className="text-[12.5px] text-muted mt-0.5">{detailOf(e)}</div>}
            </li>
          ))}
          {!rows.length && (
            <li className="py-3 text-muted text-[14px]">{loading ? 'Ачаалж байна…' : error ?? 'Бичлэг байхгүй байна.'}</li>
          )}
        </ol>
        {more && <button type="button" onClick={() => void loadMore()} disabled={loading} className={BUTTON + ' mt-3.5'}>Цааш</button>}
      </section>
    </>
  );
}
