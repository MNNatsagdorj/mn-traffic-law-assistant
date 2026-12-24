import { useState } from 'react';
import { MoonIcon, SunIcon } from './icons';

type Theme = 'light' | 'dark';

function current(): Theme {
  return document.documentElement.classList.contains('dark') ? 'dark' : 'light';
}

/**
 * Өдөр / Шөнө of the design sample, as one button: the header of a phone has
 * no room for two labels. The choice is the only thing this site keeps in
 * the browser.
 */
export function ThemeButton() {
  const [theme, setTheme] = useState<Theme>(current);
  const next: Theme = theme === 'dark' ? 'light' : 'dark';
  const toggle = () => {
    document.documentElement.classList.toggle('dark', next === 'dark');
    try { localStorage.setItem('theme', next); } catch { /* private mode */ }
    setTheme(next);
  };
  return (
    <button
      type="button"
      onClick={toggle}
      aria-label={next === 'dark' ? 'Шөнийн горим' : 'Өдрийн горим'}
      title={next === 'dark' ? 'Шөнийн горим' : 'Өдрийн горим'}
      className="w-11 h-11 rounded-lg border border-line text-muted hover:text-ink hover:bg-surface flex items-center justify-center transition-colors shrink-0"
    >
      {next === 'dark' ? <MoonIcon className="w-4 h-4" /> : <SunIcon className="w-4 h-4" />}
    </button>
  );
}
