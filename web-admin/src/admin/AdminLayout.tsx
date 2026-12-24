import { NavLink, Outlet } from 'react-router';
import { AccountMenu } from '../ui/AccountMenu';
import { Brand } from '../ui/Brand';
import { SkipLink, useMain } from '../ui/SkipLink';

/** The super-admin's pages: desk accounts and the question log. */
export function AdminLayout() {
  const main = useMain();
  return (
    <div className="min-h-screen flex flex-col bg-surface text-ink font-sans">
      <SkipLink />
      <header className="bg-card border-b border-line shrink-0">
        <div className="px-4 sm:px-6 h-14 flex items-center justify-between gap-3">
          <Brand subtitle="Удирдлага" />
          <div className="flex items-center gap-2.5 shrink-0">
            <AccountMenu subtitle="Супер админ" />
          </div>
        </div>
        <nav aria-label="Үндсэн цэс" className="flex items-center gap-6 px-4 sm:px-6 border-t border-line/70 overflow-x-auto">
          <Tab to="/admin/accounts" end>Бүртгэл</Tab>
          <Tab to="/admin/accounts/events">Бүртгэлийн түүх</Tab>
          <Tab to="/admin/questions" end>Асуултууд</Tab>
          <Tab to="/admin/questions/access">Үзсэн тэмдэглэл</Tab>
        </nav>
      </header>
      <main id="main" ref={main} tabIndex={-1} className="flex-1 flex flex-col min-h-0 overflow-y-auto">
        <Outlet />
      </main>
    </div>
  );
}

function Tab({ to, end, children }: { to: string; end?: boolean; children: string }) {
  return (
    <NavLink to={to} end={end}
             className={({ isActive }) => 'h-10 inline-flex items-center whitespace-nowrap text-[13px] transition-colors '
               + (isActive ? 'text-accent font-semibold shadow-[inset_0_-2px_0_var(--c-accent)]'
                           : 'text-muted font-medium hover:text-ink')}>
      {children}
    </NavLink>
  );
}

/** A page's error line, as on the desk. */
export function Alert({ children }: { children: string | null }) {
  if (!children) return null;
  return <p role="alert" className="alert-in m-0 px-6 py-2.5 bg-warn-bg text-reject border-b border-reject text-[14px]">{children}</p>;
}

export const BUTTON = 'h-8 px-3 rounded-lg border border-line bg-card text-[12.5px] font-medium hover:bg-elevated disabled:opacity-50 press';
