/** The shield mark and name of the design sample, with this site's subtitle. */
export function Brand({ subtitle }: { subtitle: string }) {
  return (
    <div className="flex items-center gap-2.5 min-w-0">
      <div className="w-7 h-7 rounded-lg bg-primary text-white flex items-center justify-center shrink-0" aria-hidden>
        <svg className="w-4 h-4" fill="none" stroke="currentColor" strokeWidth="1.75" viewBox="0 0 24 24">
          <path strokeLinecap="round" strokeLinejoin="round" d="M12 3l7 3v5.5c0 4.5-3 8.2-7 9.6-4-1.4-7-5.1-7-9.6V6l7-3z" />
          <path strokeLinecap="round" strokeLinejoin="round" d="M9.5 12l1.8 1.8L14.8 10" />
        </svg>
      </div>
      <div className="min-w-0">
        <h1 className="text-[15.5px] font-bold tracking-[-0.02em] leading-tight truncate">Замын Хууль</h1>
        <p className="text-[11px] text-muted truncate leading-tight">{subtitle}</p>
      </div>
    </div>
  );
}
