import { useState } from 'react';
import { MoonIcon, SunIcon } from './icons';

type Theme = 'light' | 'dark';

function current(): Theme {
  return document.documentElement.classList.contains('dark') ? 'dark' : 'light';
}

/**
 * Puts the page in the other theme in one step. Buttons and links fade their
 * colours on hover; left alone they would also fade into the new theme while
 * the page behind them changes at once, and the switch would show in two
 * steps. So nothing transitions for the two frames the switch takes,
 * except the button's own icon turning into the other one.
 */
function applyTheme(dark: boolean) {
  const root = document.documentElement;
  root.classList.add('theme-switch');
  root.classList.toggle('dark', dark);
  const frame = typeof requestAnimationFrame === 'function' ? requestAnimationFrame : (f: () => void) => setTimeout(f, 16);
  frame(() => frame(() => root.classList.remove('theme-switch')));
}

/**
 * Өдөр / Шөнө of the design sample, as one button: the header of a phone has
 * no room for two labels. The choice is the only thing this site keeps in
 * the browser.
 */
export function ThemeButton() {
  const [theme, setTheme] = useState<Theme>(current);
  // The icon turns into the other one after a click, not when the page loads.
  const [toggled, setToggled] = useState(false);
  const next: Theme = theme === 'dark' ? 'light' : 'dark';
  const toggle = () => {
    applyTheme(next === 'dark');
    try { localStorage.setItem('theme', next); } catch { /* private mode */ }
    setTheme(next);
    setToggled(true);
  };
  const Glyph = next === 'dark' ? MoonIcon : SunIcon;
  return (
    <button
      type="button"
      onClick={toggle}
      aria-label={next === 'dark' ? 'Шөнийн горим' : 'Өдрийн горим'}
      title={next === 'dark' ? 'Шөнийн горим' : 'Өдрийн горим'}
      className="w-11 h-11 rounded-lg border border-line text-muted hover:text-ink hover:bg-surface flex items-center justify-center press shrink-0"
    >
      <Glyph key={next} className={'w-4 h-4' + (toggled ? ' swap-in' : '')} />
    </button>
  );
}
