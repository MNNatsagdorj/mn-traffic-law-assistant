import { useState, type FormEvent } from 'react';
import { Navigate, useLocation } from 'react-router';
import { messageOf } from '../api/client';
import { Brand } from '../ui/Brand';
import { ThemeToggle } from '../ui/ThemeToggle';
import { homeOf } from '../lib/roles';
import { useAuth } from './AuthProvider';

export function LoginPage() {
  const { me, notice, signIn } = useAuth();
  const location = useLocation();
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  if (me?.authenticated) {
    const from = (location.state as { from?: string } | null)?.from;
    return <Navigate to={from && from !== '/login' ? from : homeOf(me)} replace />;
  }

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (busy) return;
    setBusy(true);
    setError(null);
    try {
      await signIn(username, password);
    } catch (err) {
      setError(messageOf(err));
      setPassword('');
    } finally {
      setBusy(false);
    }
  };

  const field = 'w-full h-10 bg-surface border border-line rounded-lg px-3 text-[14px] focus:outline-none focus:border-accent';
  return (
    <div className="min-h-screen bg-page text-ink font-sans flex flex-col">
      <div className="flex justify-end p-3"><ThemeToggle /></div>
      <main className="flex-1 flex items-start sm:items-center justify-center px-4 pb-16">
        <form onSubmit={submit} aria-label="Нэвтрэх"
              className="w-full max-w-sm bg-card border border-line rounded-card p-6 flex flex-col gap-4">
          <Brand subtitle="Удирдлагын хэсэг" />
          {(error ?? notice) && (
            <p role="alert" className="m-0 px-3 py-2 rounded-lg bg-warn-bg text-reject text-[13px]">{error ?? notice}</p>
          )}
          <label className="flex flex-col gap-1.5 text-[12.5px] font-medium text-muted">
            Нэвтрэх нэр
            <input className={field} value={username} onChange={e => setUsername(e.target.value)}
                   autoComplete="username" autoCapitalize="none" spellCheck={false} required autoFocus />
          </label>
          <label className="flex flex-col gap-1.5 text-[12.5px] font-medium text-muted">
            Нууц үг
            <input className={field} type="password" value={password} onChange={e => setPassword(e.target.value)}
                   autoComplete="current-password" required />
          </label>
          <button type="submit" disabled={busy}
                  className="h-10 rounded-lg bg-primary text-white text-[14px] font-semibold hover:opacity-90 disabled:opacity-60">
            {busy ? 'Нэвтэрч байна…' : 'Нэвтрэх'}
          </button>
          <p className="m-0 text-[11.5px] text-muted leading-relaxed">
            Зөвхөн дотоод сүлжээнээс. 30 минут идэвхгүй байвал автоматаар гарна.
          </p>
        </form>
      </main>
    </div>
  );
}
