import { useState } from 'react';
import { useAuth } from '../auth/AuthProvider';
import { PasswordDialog } from './PasswordDialog';
import { ThemeToggle } from './ThemeToggle';

/** Who is signed in, their own password, the theme, sign-out: the right of every header. */
export function AccountMenu({ subtitle }: { subtitle: string }) {
  const { me, signOut } = useAuth();
  const [changing, setChanging] = useState(false);
  const button = 'h-8 px-2.5 rounded-lg border border-line text-[12px] font-medium hover:bg-elevated press';
  return (
    <>
      <span className="hidden md:flex flex-col items-end leading-tight">
        <span className="text-[13px] font-medium" data-testid="who">{me?.displayName} ({me?.username})</span>
        <span className="text-[12px] text-muted" data-testid="stage">{subtitle}</span>
      </span>
      <button type="button" onClick={() => setChanging(true)} className={button}>Нууц үг</button>
      <ThemeToggle />
      <button type="button" onClick={() => void signOut()} className={button}>Гарах</button>
      {changing && <PasswordDialog onClose={() => setChanging(false)} />}
    </>
  );
}
