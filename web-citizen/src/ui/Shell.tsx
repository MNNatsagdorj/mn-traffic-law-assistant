import type { ReactNode } from 'react';
import { NavLink, Outlet, useNavigate } from 'react-router';
import { useAsk } from '../ask/AskContext';
import { useLaws } from '../laws/LawsContext';
import { corpusDay } from '../lib/format';
import { Brand } from './Brand';
import { BookIcon, ChatIcon, InfoIcon, ListIcon, PlusIcon } from './icons';
import { ThemeButton } from './ThemeButton';

/** The tabs of the design sample but Үнэлгээ, which was left out by decision. */
const TABS: { to: string; label: string; icon: ReactNode }[] = [
  { to: '/', label: 'Асуух', icon: <ChatIcon className="w-[18px] h-[18px]" /> },
  { to: '/rules', label: 'Дүрэм', icon: <BookIcon className="w-[18px] h-[18px]" /> },
  { to: '/fines', label: 'Торгууль', icon: <ListIcon className="w-[18px] h-[18px]" /> },
  { to: '/help', label: 'Тусламж', icon: <InfoIcon className="w-[18px] h-[18px]" /> },
];

/** The frame around every page: the header, the page, and on a phone the tab bar under it. */
export function Shell() {
  const { turns, reset } = useAsk();
  const { byId } = useLaws();
  const navigate = useNavigate();
  const day = corpusDay(byId);

  const startOver = () => {
    reset();
    navigate('/');
  };

  return (
    <div className="h-full bg-page text-ink font-sans">
      <div className="h-full max-w-[920px] mx-auto flex flex-col bg-surface sm:border-x border-line">
        <header className="shrink-0 bg-card border-b border-line px-4 sm:px-6 pt-[env(safe-area-inset-top)]">
          <div className="h-14 flex items-center justify-between gap-3">
            <Brand />
            <div className="flex items-center gap-2 shrink-0">
              {day && (
                <span className="hidden md:inline tabular text-[11.5px] text-muted" title="Хуулийн бичвэрийг legalinfo.mn сайтаас авсан өдөр">
                  Хуулийн бичвэр: {day}
                </span>
              )}
              {turns.length > 0 && (
                <button type="button" onClick={startOver}
                        className="inline-flex items-center gap-1.5 h-8 px-2.5 rounded-lg border border-line text-[12.5px] font-medium hover:bg-surface transition-colors">
                  <PlusIcon className="w-3.5 h-3.5" />
                  <span>Шинэ асуулт</span>
                </button>
              )}
              <ThemeButton />
            </div>
          </div>
          <nav aria-label="Үндсэн цэс" className="hidden sm:flex gap-5 -mb-px">
            {TABS.map(tab => (
              <NavLink key={tab.to} to={tab.to} end
                       className={({ isActive }) => 'pb-2.5 pt-0.5 text-[13px] font-medium border-b-2 transition-colors '
                         + (isActive ? 'border-accent text-accent' : 'border-transparent text-muted hover:text-ink')}>
                {tab.label}
              </NavLink>
            ))}
          </nav>
        </header>

        <main className="flex-1 min-h-0 flex flex-col">
          <Outlet />
        </main>

        <nav aria-label="Үндсэн цэс" className="sm:hidden shrink-0 bg-card border-t border-line pb-[env(safe-area-inset-bottom)]">
          <div className="grid grid-cols-4">
            {TABS.map(tab => (
              <NavLink key={tab.to} to={tab.to} end
                       className={({ isActive }) => 'flex flex-col items-center gap-0.5 py-2 text-[11px] font-medium transition-colors '
                         + (isActive ? 'text-accent' : 'text-muted')}>
                {tab.icon}
                <span>{tab.label}</span>
              </NavLink>
            ))}
          </div>
        </nav>
      </div>
    </div>
  );
}
