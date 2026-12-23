// The 24-grid stroke icons of the design sample, one component each.
import type { ReactNode } from 'react';

function Icon({ className, width = 1.75, children }: { className?: string; width?: number; children: ReactNode }) {
  return (
    <svg className={className} fill="none" stroke="currentColor" strokeWidth={width} strokeLinecap="round"
         strokeLinejoin="round" viewBox="0 0 24 24" aria-hidden focusable="false">
      {children}
    </svg>
  );
}

type P = { className?: string };

export const ShieldIcon = ({ className }: P) => (
  <Icon className={className}>
    <path d="M12 3l7 3v5.5c0 4.5-3 8.2-7 9.6-4-1.4-7-5.1-7-9.6V6l7-3z" />
    <path d="M9.5 12l1.8 1.8L14.8 10" />
  </Icon>
);
export const ArrowIcon = ({ className }: P) => <Icon className={className} width={2}><path d="M5 12h14m-6-6l6 6-6 6" /></Icon>;
export const PlusIcon = ({ className }: P) => <Icon className={className}><path d="M12 5v14M5 12h14" /></Icon>;
export const ChevronIcon = ({ className }: P) => <Icon className={className} width={2}><path d="M6 9l6 6 6-6" /></Icon>;
export const CheckIcon = ({ className }: P) => <Icon className={className} width={2.25}><path d="M5 12.5l4.5 4.5L19 7.5" /></Icon>;
export const SpinnerIcon = ({ className }: P) => (
  <Icon className={'spinner ' + (className ?? '')} width={2.25}><path d="M12 3a9 9 0 109 9" /></Icon>
);
export const AlertIcon = ({ className }: P) => (
  <Icon className={className}>
    <path d="M12 9v4m0 4h.01M10.3 3.9L2.2 18a2 2 0 001.7 3h16.2a2 2 0 001.7-3L13.7 3.9a2 2 0 00-3.4 0z" />
  </Icon>
);
export const InfoIcon = ({ className }: P) => (
  <Icon className={className}><circle cx="12" cy="12" r="8.5" /><path d="M12 8v4m0 4h.01" /></Icon>
);
export const ClockIcon = ({ className }: P) => (
  <Icon className={className}><circle cx="12" cy="12" r="8.5" /><path d="M12 7.5V12l3 2" /></Icon>
);
export const DocIcon = ({ className }: P) => (
  <Icon className={className}><path d="M9 12h6m-6 4h4M7 4h10a2 2 0 012 2v12a2 2 0 01-2 2H7a2 2 0 01-2-2V6a2 2 0 012-2z" /></Icon>
);
export const NoEntryIcon = ({ className }: P) => (
  <Icon className={className}><circle cx="12" cy="12" r="8.5" /><path d="M6.5 6.5l11 11" /></Icon>
);
export const ChatIcon = ({ className }: P) => (
  <Icon className={className}><path d="M21 12a8 8 0 01-8 8H5l2.1-3.2A8 8 0 1121 12z" /></Icon>
);
export const PhoneIcon = ({ className }: P) => (
  <Icon className={className}>
    <path d="M22 16.9v3a2 2 0 01-2.2 2A19.8 19.8 0 013.1 5.2 2 2 0 015.1 3h3a2 2 0 012 1.7c.1 1 .4 1.9.7 2.8a2 2 0 01-.5 2.1L9.1 10.9a16 16 0 004 4l1.3-1.2a2 2 0 012.1-.5c.9.3 1.8.6 2.8.7a2 2 0 011.7 2z" />
  </Icon>
);
export const ExternalIcon = ({ className }: P) => (
  <Icon className={className}><path d="M14 5h5v5m0-5l-8 8M10 6H6.5A1.5 1.5 0 005 7.5v10A1.5 1.5 0 006.5 19h10a1.5 1.5 0 001.5-1.5V14" /></Icon>
);
export const SunIcon = ({ className }: P) => (
  <Icon className={className}>
    <circle cx="12" cy="12" r="3.6" />
    <path d="M12 3v2m0 14v2M3 12h2m14 0h2M5.6 5.6L7 7m10 10l1.4 1.4M5.6 18.4L7 17m10-10l1.4-1.4" />
  </Icon>
);
export const MoonIcon = ({ className }: P) => <Icon className={className}><path d="M20 14.5A8 8 0 019.5 4a8 8 0 1010.5 10.5z" /></Icon>;
export const StopIcon = ({ className }: P) => <Icon className={className}><rect x="7" y="7" width="10" height="10" rx="1.5" /></Icon>;
export const BookIcon = ({ className }: P) => (
  <Icon className={className}>
    <path d="M12 6.2v13.6m0-13.6C10.5 5 8.5 4.5 6 4.5c-1.1 0-2 .2-3 .5v13.5c1-.3 1.9-.5 3-.5 2.5 0 4.5.5 6 1.8m0-13.6c1.5-1.2 3.5-1.7 6-1.7 1.1 0 2 .2 3 .5v13.5c-1-.3-1.9-.5-3-.5-2.5 0-4.5.5-6 1.8" />
  </Icon>
);
export const ListIcon = ({ className }: P) => (
  <Icon className={className}><rect x="4" y="4" width="16" height="16" rx="2.5" /><path d="M8 9h8M8 13h8M8 17h4" /></Icon>
);
