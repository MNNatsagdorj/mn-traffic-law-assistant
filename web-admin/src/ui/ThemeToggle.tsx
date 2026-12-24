import { useState } from 'react';

type Theme = 'light' | 'dark';

function current(): Theme {
  return document.documentElement.classList.contains('dark') ? 'dark' : 'light';
}

/**
 * Puts the page in the other theme in one step. Buttons and links fade their
 * colours on hover; left alone they would also fade into the new theme while
 * the page behind them changes at once, and the switch would show in two
 * steps. So nothing transitions for the two frames the switch takes.
 */
function applyTheme(dark: boolean) {
  const root = document.documentElement;
  root.classList.add('theme-switch');
  root.classList.toggle('dark', dark);
  const frame = typeof requestAnimationFrame === 'function' ? requestAnimationFrame : (f: () => void) => setTimeout(f, 16);
  frame(() => frame(() => root.classList.remove('theme-switch')));
}

/** Өдөр / Шөнө, as in the design sample; remembered in this browser. */
export function ThemeToggle() {
  const [theme, setTheme] = useState<Theme>(current);
  const choose = (t: Theme) => {
    applyTheme(t === 'dark');
    try { localStorage.setItem('theme', t); } catch { /* private mode */ }
    setTheme(t);
  };
  const item = (t: Theme, label: string) => (
    <button
      type="button"
      aria-pressed={theme === t}
      onClick={() => choose(t)}
      className={'px-2.5 py-1 text-[12.5px] font-medium rounded-md press '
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
