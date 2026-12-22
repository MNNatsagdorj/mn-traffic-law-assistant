import { NavLink, Outlet } from 'react-router';
import type { Kind, Progress } from '../api/client';
import { stageLabel, useAuth } from '../auth/AuthProvider';
import { Brand } from '../ui/Brand';
import { ThemeToggle } from '../ui/ThemeToggle';
import { useReview } from './ReviewContext';

/** Header, tabs and the type filter around the desk and the history list. */
export function ReviewLayout() {
  const { me, signOut } = useAuth();
  const { kind, setKind } = useReview();

  return (
    <div className="min-h-screen flex flex-col bg-surface text-ink font-sans">
      <header className="bg-card border-b border-line shrink-0">
        <div className="px-4 sm:px-6 h-14 flex items-center justify-between gap-3">
          <Brand subtitle="Хянан баталгаажуулах" />
          <div className="flex items-center gap-2.5 shrink-0">
            <Counts />
            <span className="hidden md:flex flex-col items-end leading-tight">
              <span className="text-[13px] font-medium" data-testid="who">{me?.displayName} ({me?.username})</span>
              <span className="text-[11px] text-muted" data-testid="stage">{stageLabel(me?.stage ?? null)}</span>
            </span>
            <ThemeToggle />
            <button type="button" onClick={() => void signOut()}
                    className="h-8 px-2.5 rounded-lg border border-line text-[12px] font-medium hover:bg-elevated">
              Гарах
            </button>
          </div>
        </div>
        <nav aria-label="Үндсэн цэс" className="flex items-center gap-6 px-4 sm:px-6 border-t border-line/70">
          <Tab to="/review" end>Хянах</Tab>
          <Tab to="/review/history">Түүх</Tab>
          <select aria-label="Төрөл" value={kind} onChange={e => setKind(e.target.value as Kind | '')}
                  className="ml-auto my-1.5 h-8 px-2 rounded-lg border border-line bg-surface text-[13px]">
            <option value="">Бүгд</option>
            <option value="deadline">Хугацаа</option>
            <option value="penalty">Торгууль</option>
          </select>
        </nav>
      </header>
      <main className="flex-1 flex flex-col min-h-0">
        <Outlet />
      </main>
    </div>
  );
}

function Tab({ to, end, children }: { to: string; end?: boolean; children: string }) {
  return (
    <NavLink to={to} end={end}
             className={({ isActive }) => 'h-10 inline-flex items-center text-[13px] transition-colors '
               + (isActive ? 'text-accent font-semibold shadow-[inset_0_-2px_0_var(--c-accent)]'
                           : 'text-muted font-medium hover:text-ink')}>
      {children}
    </NavLink>
  );
}

/** What waits for this account's stage, under the current filter. */
function Counts() {
  const { progress, legal, kind } = useReview();
  if (!progress) return null;
  const sum = (f: (p: Progress) => number) =>
    progress.filter(p => !kind || p.kind === kind).reduce((n, p) => n + f(p), 0);
  const waiting = legal ? sum(p => p.readyForOfficial) : sum(p => p.needsQa);
  return (
    <span data-testid="counts"
          className="hidden sm:inline-flex items-center gap-1.5 px-2 py-0.5 rounded-full bg-surface border border-line text-[11px] font-medium text-muted tabular">
      <span className="w-1.5 h-1.5 rounded-full bg-qa" aria-hidden />
      Хүлээгдэж буй {waiting}
      <span aria-hidden>·</span>
      <span className="w-1.5 h-1.5 rounded-full bg-approve" aria-hidden />
      Баталгаажсан {sum(p => p.signedOff)}
    </span>
  );
}
