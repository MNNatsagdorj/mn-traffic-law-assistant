import { useEffect, useRef } from 'react';
import { useLocation } from 'react-router';

/** The first stop of the keyboard on a page with a header: straight to the page itself. */
export function SkipLink() {
  return (
    <a href="#main"
       className="sr-only focus:not-sr-only focus:fixed focus:top-2 focus:left-2 focus:z-50 focus:px-4 focus:py-2.5 focus:rounded-lg focus:bg-card focus:text-ink focus:text-[14px] focus:font-semibold focus:shadow-lg">
      Үндсэн агуулга руу шилжих
    </a>
  );
}

/**
 * The page's <main>: the skip link's target, and where the keyboard and a
 * screen reader go on from after a move to another tab (WCAG 2.4.3), not the
 * tab left behind.
 */
export function useMain() {
  const { pathname } = useLocation();
  const main = useRef<HTMLElement>(null);
  const shown = useRef(pathname);
  useEffect(() => {
    if (shown.current === pathname) return;
    shown.current = pathname;
    main.current?.focus({ preventScroll: true });
  }, [pathname]);
  return main;
}
