import { createContext, useCallback, useContext, useEffect, useState, type ReactNode } from 'react';
import * as api from '../api/client';

interface Auth {
  /** null until the first /api/auth/me answers */
  me: api.Me | null;
  /** why the sign-in screen is showing, e.g. the session ended */
  notice: string | null;
  /** set when /api/auth/me itself failed (backend down) */
  error: string | null;
  /** The password; resolves with what the second step needs. */
  signIn(username: string, password: string): Promise<api.LoginStep>;
  /** The code from the authenticator app; signed in when it resolves. */
  confirm(code: string): Promise<void>;
  signOut(): Promise<void>;
  retry(): void;
}

const AuthContext = createContext<Auth | null>(null);

export function useAuth(): Auth {
  const a = useContext(AuthContext);
  if (!a) throw new Error('useAuth outside AuthProvider');
  return a;
}

export function AuthProvider({ children }: { children: ReactNode }) {
  const [me, setMe] = useState<api.Me | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    let live = true;
    api.me().then(
      m => { if (live) { setMe(m); setError(null); } },
      e => { if (live) setError(api.messageOf(e)); });
    return () => { live = false; };
  }, [attempt]);

  // A staff request answered 401: the session ended (timeout, sign-out in
  // another tab, a restarted redis). Back to sign-in, saying why.
  useEffect(() => {
    api.onSignedOut(() => {
      setNotice(api.SESSION_ENDED);
      setMe(m => (m ? { ...m, authenticated: false, username: null, displayName: null, role: null, stage: null } : m));
      api.me().then(setMe, () => {});
    });
    return () => api.onSignedOut(null);
  }, []);

  const signIn = useCallback(async (username: string, password: string) => {
    const step = await api.login(username, password);
    setNotice(null);
    return step;
  }, []);

  const confirm = useCallback(async (code: string) => {
    const m = await api.secondFactor(code);
    setNotice(null);
    setMe(m);
  }, []);

  const signOut = useCallback(async () => {
    try {
      setMe(await api.logout());
    } catch {
      // Signed out or not, show the sign-in screen; the next request decides.
      setMe(m => (m ? { ...m, authenticated: false } : m));
    }
    setNotice(null);
  }, []);

  const retry = useCallback(() => setAttempt(n => n + 1), []);

  return (
    <AuthContext.Provider value={{ me, notice, error, signIn, confirm, signOut, retry }}>
      {children}
    </AuthContext.Provider>
  );
}

export const stageLabel = (stage: string | null) =>
  stage === 'legal' ? 'Хууль зүйн баталгаа' : 'Хөгжүүлэгчийн шалгалт';
