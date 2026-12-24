import { ShieldIcon } from './icons';

/** The shield mark and name of the design sample. */
export function Brand() {
  return (
    <div className="flex items-center gap-2.5 min-w-0">
      <div className="w-7 h-7 rounded-lg bg-primary text-white flex items-center justify-center shrink-0">
        <ShieldIcon className="w-4 h-4" />
      </div>
      <div className="min-w-0">
        <h1 className="text-[17px] font-bold tracking-[-0.02em] leading-tight truncate">Замын Хууль</h1>
        {/* Too long for a phone's header, where only its first words would show. */}
        <p className="hidden sm:block text-[13px] text-muted truncate leading-tight">Замын хөдөлгөөний хуулийн мэдээллийн туслах</p>
      </div>
    </div>
  );
}
