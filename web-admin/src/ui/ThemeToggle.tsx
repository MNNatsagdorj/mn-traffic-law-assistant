import { useState } from 'react';

type Theme = 'light' | 'dark';

function current(): Theme {
  return document.documentElement.classList.contains('dark') ? 'dark' : 'light';
}

/** Өдөр / Шөнө, as in the design sample; remembered in this browser. */
export function ThemeToggle() {
  const [theme, setTheme] = useState<Theme>(current);
  const choose = (t: Theme) => {
    document.documentElement.classList.toggle('dark', t === 'dark');
    try { localStorage.setItem('theme', t); } catch { /* private mode */ }
    setTheme(t);
  };
  const item = (t: Theme, label: string) => (
    <button
      type="button"
      aria-pressed={theme === t}
      onClick={() => choose(t)}
      className={'px-2.5 py-1 text-[11.5px] font-medium rounded-md transition-colors '
        + (theme === t ? 'bg-card text-accent shadow-sm' : 'text-muted hover:text-ink')}
    >
      {label}
    </button>
  );
  return (
    <div role="group" aria-label="Өнгө" className="inline-flex items-center bg-surface p-0.5 rounded-lg border border-line">
      {item('light', 'Өдөр')}
      {item('dark', 'Шөнө')}
    </div>
  );
}
