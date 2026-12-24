import { useState, type FormEvent } from 'react';
import { Navigate, useLocation } from 'react-router';
import { ApiError, messageOf, type LoginStep } from '../api/client';
import { Brand } from '../ui/Brand';
import { QrCode } from '../ui/QrCode';
import { SwapText } from '../ui/SwapText';
import { ThemeToggle } from '../ui/ThemeToggle';
import { homeOf } from '../lib/roles';
import { useAuth } from './AuthProvider';

const FIELD = 'w-full h-10 bg-surface border border-field rounded-lg px-3 text-[14px]';
const SUBMIT = 'h-10 rounded-lg bg-primary text-white text-[14px] font-semibold hover:opacity-90 disabled:opacity-60 press';

/** "ABCDEFGH..." → "ABCD EFGH ...": easier to type into an app by hand. */
function inFours(secret: string): string {
  return secret.replace(/(.{4})(?=.)/g, '$1 ');
}

/**
 * Sign-in in two steps: the name and password, then a six-digit code from an
 * authenticator app. An account without one sets it up here, at its first
 * sign-in: the QR code (or the key as text) goes into the app, and the
 * app's first code proves it and stores it.
 */
export function LoginPage() {
  const { me, notice, signIn, confirm } = useAuth();
  const location = useLocation();
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [step, setStep] = useState<LoginStep | null>(null);
  const [code, setCode] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  // Which way the last move between the two steps went; none on arrival.
  const [came, setCame] = useState<'from-right' | 'from-left' | null>(null);

  if (me?.authenticated) {
    const from = (location.state as { from?: string } | null)?.from;
    return <Navigate to={from && from !== '/login' ? from : homeOf(me)} replace />;
  }

  const submitPassword = async (e: FormEvent) => {
    e.preventDefault();
    if (busy) return;
    setBusy(true);
    setError(null);
    try {
      setStep(await signIn(username, password));
      setCame('from-right');
      setCode('');
    } catch (err) {
      setError(messageOf(err));
    } finally {
      setPassword('');
      setBusy(false);
    }
  };

  const startAgain = (message: string | null) => {
    setStep(null);
    setCame('from-left');
    setCode('');
    setError(message);
  };

  const submitCode = async (e: FormEvent) => {
    e.preventDefault();
    if (busy) return;
    setBusy(true);
    setError(null);
    try {
      await confirm(code);
    } catch (err) {
      // 409: the password step expired or no longer holds; anything else
      // (a wrong code, too many) is said here and another code may follow.
      if (err instanceof ApiError && err.status === 409) startAgain(err.message);
      else setError(messageOf(err));
      setCode('');
    } finally {
      setBusy(false);
    }
  };

  const shown = error ?? (step ? null : notice);
  const alert = shown && (
    <p role="alert" className="alert-in m-0 px-3 py-2 rounded-lg bg-warn-bg text-reject text-[13px]">{shown}</p>
  );

  return (
    <div className="min-h-screen bg-page text-ink font-sans flex flex-col">
      <div className="flex justify-end p-3"><ThemeToggle /></div>
      <main className="flex-1 flex items-start sm:items-center justify-center px-4 pb-16">
        {!step ? (
          <form key="password" onSubmit={submitPassword} aria-label="Нэвтрэх"
                className={'w-full max-w-sm bg-card border border-line rounded-card p-6 flex flex-col gap-4'
                  + (came === 'from-left' ? ' step-in from-left' : '')}>
            <Brand subtitle="Удирдлагын хэсэг" />
            {alert}
            <label className="flex flex-col gap-1.5 text-[12.5px] font-medium text-muted">
              Нэвтрэх нэр
              <input className={FIELD} value={username} onChange={e => setUsername(e.target.value)}
                     autoComplete="username" autoCapitalize="none" spellCheck={false} required autoFocus />
            </label>
            <label className="flex flex-col gap-1.5 text-[12.5px] font-medium text-muted">
              Нууц үг
              <input className={FIELD} type="password" value={password} onChange={e => setPassword(e.target.value)}
                     autoComplete="current-password" required />
            </label>
            <button type="submit" disabled={busy} className={SUBMIT}>
              <SwapText text={busy ? 'Шалгаж байна…' : 'Үргэлжлүүлэх'} />
            </button>
            <p className="m-0 text-[12.5px] text-muted leading-relaxed">
              Нууц үгийн дараа баталгаажуулах аппын 6 оронтой код асууна. Зөвхөн дотоод сүлжээнээс. 30 минут
              идэвхгүй байвал автоматаар гарна.
            </p>
          </form>
        ) : (
          <form key="code" onSubmit={submitCode} aria-label="Баталгаажуулах код"
                className={'w-full bg-card border border-line rounded-card p-6 flex flex-col gap-4 '
                  + (step.next === 'setup' ? 'max-w-md' : 'max-w-sm')
                  + (came === 'from-right' ? ' step-in from-right' : '')}>
            <Brand subtitle="Удирдлагын хэсэг" />
            {step.next === 'setup' && step.secret && step.otpauthUri ? (
              <div className="flex flex-col gap-3">
                <h2 className="m-0 text-[15px] font-semibold">Хоёр дахь алхмыг тохируулах</h2>
                <ol className="m-0 pl-4 list-decimal space-y-1 text-[12.5px] leading-relaxed text-muted">
                  <li>Утсандаа баталгаажуулах апп (Google Authenticator, Microsoft Authenticator г.м.) суулгана.</li>
                  <li>Апп-аар доорх QR кодыг уншуулна. Уншуулж чадахгүй бол түлхүүрийг гараар оруулна.</li>
                  <li>Аппын харуулсан 6 оронтой кодыг доор бичнэ.</li>
                </ol>
                <QrCode text={step.otpauthUri} label="Баталгаажуулах аппад уншуулах QR код"
                        className="w-48 h-48 self-center rounded-lg border border-line" />
                <div className="text-[12px] text-muted">
                  Түлхүүр (гараар оруулах бол):
                  <code data-testid="secret"
                        className="block mt-1 px-3 py-2 rounded-lg bg-surface border border-line font-mono text-[13px] text-ink tracking-wider break-all select-all">
                    {inFours(step.secret)}
                  </code>
                </div>
                <p className="m-0 text-[12.5px] text-muted leading-relaxed">
                  Энэ түлхүүрийг хэнд ч бүү үзүүл. Утсаа солих эсвэл гээвэл супер админ шинээр тохируулах боломж
                  олгоно.
                </p>
              </div>
            ) : (
              <p className="m-0 text-[13px] leading-relaxed">
                Баталгаажуулах аппын одоо харуулж буй 6 оронтой кодыг оруулна уу.
              </p>
            )}
            {alert}
            <label className="flex flex-col gap-1.5 text-[12.5px] font-medium text-muted">
              6 оронтой код
              <input className={FIELD + ' tabular tracking-[0.3em] text-[16px]'} value={code}
                     onChange={e => setCode(e.target.value.replace(/[^\d\s]/g, '').slice(0, 7))}
                     inputMode="numeric" autoComplete="one-time-code" pattern="\s*\d{3}\s?\d{3}\s*"
                     placeholder="000000" required autoFocus />
            </label>
            <button type="submit" disabled={busy} className={SUBMIT}>
              <SwapText text={busy ? 'Шалгаж байна…' : 'Нэвтрэх'} />
            </button>
            <button type="button" onClick={() => startAgain(null)}
                    className="h-8 text-[12.5px] text-muted hover:text-ink">
              Буцах
            </button>
          </form>
        )}
      </main>
    </div>
  );
}
