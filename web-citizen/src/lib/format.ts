// How the answer's figures are written out. Every number here is the
// backend's own: this file only formats, it never computes an amount or a date.
import type { Citation, Deadline, Law, Penalty, Sanction } from '../api/chat';

/** 400000 → "400,000". Not Intl: the grouping must not depend on the browser's locale data. */
export function grouped(n: number): string {
  return Math.trunc(n).toString().replace(/\B(?=(\d{3})+(?!\d))/g, ',');
}

/**
 * A range as the law states it: "20,000 ₮", "20,000–100,000 ₮", "100,000 ₮
 * хүртэл" when there is no lower bound. With no upper bound it reads
 * "хамгийн багадаа 20,000 ₮": "20,000-аас дээш" would need a suffix that
 * follows vowel harmony.
 */
function span(min: number | null | undefined, max: number | null | undefined, unit: string): string | null {
  const lo = min ?? null;
  const hi = max ?? null;
  if (lo === null && hi === null) return null;
  if (lo === null) return `${grouped(hi!)} ${unit} хүртэл`;
  if (hi === null) return `хамгийн багадаа ${grouped(lo)} ${unit}`;
  if (lo === hi) return `${grouped(lo)} ${unit}`;
  return `${grouped(lo)}–${grouped(hi)} ${unit}`;
}

/** The fine in төгрөг, or null when the law's units could not be turned into money. */
export function fineMnt(p: Penalty): string | null {
  return span(p.mntMin, p.mntMax, '₮');
}

/** The fine in the law's own units (нэгж). */
export function fineUnits(p: Penalty): string | null {
  return span(p.unitsMin, p.unitsMax, 'нэгж');
}

function months(n: number): string {
  return n % 12 === 0 ? `${n} сар (${n / 12} жил)` : `${n} сар`;
}

/**
 * Deprivation of the driving licence, which comes with the fine. Null when
 * the law prescribes none. A null maximum means the law names no term; a null
 * minimum means "up to".
 */
export function licenceTerm(p: Pick<Penalty, 'licenceDeprived' | 'licenceMonthsMin' | 'licenceMonthsMax'>): string | null {
  if (!p.licenceDeprived) return null;
  const lo = p.licenceMonthsMin ?? null;
  const hi = p.licenceMonthsMax ?? null;
  if (hi === null) return lo === null ? 'Хугацааг хуульд заагаагүй' : `хамгийн багадаа ${months(lo)}`;
  if (lo === null) return `${months(hi)} хүртэл`;
  if (lo === hi) return months(hi);
  return `${lo}–${months(hi)}`;
}

/** Detention, in Зөрчлийн тухай хууль the alternative to the fine. */
export function detentionTerm(p: Pick<Penalty, 'detentionDaysMin' | 'detentionDaysMax'>): string | null {
  return span(p.detentionDaysMin, p.detentionDaysMax, 'хоног');
}

const SUBJECTS: Record<string, string> = {
  individual: 'Хувь хүн',
  legal_entity: 'Хуулийн этгээд',
  permit_holder: 'Зөвшөөрөл эзэмшигч',
};

/** Whom the amount applies to; null when the parsed row does not say. */
export function subjectLabel(subject: string | null | undefined): string | null {
  return subject ? SUBJECTS[subject] ?? null : null;
}

/**
 * The fines of one part of an article, in one line: the amount for a person
 * when the part names one (most readers are), else for everyone it names.
 * Picks the lowest and the highest of the backend's amounts; adds nothing up.
 */
export function partFine(sanctions: Sanction[]): { amount: string; subject: string | null; verified: boolean } | null {
  if (sanctions.length === 0) return null;
  const people = sanctions.filter(s => s.subject === 'individual');
  const pool = people.length ? people : sanctions;
  const amounts = pool.map(s => s.mnt);
  const subjects = new Set(pool.map(s => s.subject));
  return {
    amount: span(Math.min(...amounts), Math.max(...amounts), '₮')!,
    subject: subjects.size === 1 ? subjectLabel(pool[0].subject) : null,
    verified: pool.every(s => s.verified),
  };
}

const KINDS: Record<string, string> = {
  appeal: 'Гомдол гаргах',
  pay_fine: 'Торгууль төлөх',
  notify_insurer: 'Даатгагчид мэдэгдэх',
  report_accident: 'Ослыг мэдэгдэх',
  register_vehicle: 'Тээврийн хэрэгсэл бүртгүүлэх',
  submit_document: 'Баримт бичиг гаргаж өгөх',
};

/** What the clock is for. An unknown kind is still a deadline. */
export function deadlineKind(kind: string | null | undefined): string {
  return (kind && KINDS[kind]) || 'Хугацаа';
}

const UNITS: Record<string, string> = { week: 'долоо хоног', month: 'сар', year: 'жил' };

/**
 * The window with its day basis in the words themselves: "ажлын 5 өдөр" is
 * not "5 хоног", and on a real calendar the two end on different dates.
 */
export function deadlineSpan(d: Deadline): string {
  const value = grouped(d.value);
  if (d.unit === 'day' || !d.unit) {
    if (d.dayBasis === 'working') return `ажлын ${value} өдөр`;
    if (d.dayBasis === 'calendar') return `хуанлийн ${value} хоног`;
    return `${value} хоног`;
  }
  const unit = UNITS[d.unit] ?? d.unit;
  return d.dayBasis === 'working' ? `${value} ${unit} (ажлын өдрөөр)` : `${value} ${unit}`;
}

/** How the days are counted, said outright under every deadline. */
export function dayBasisNote(d: Deadline): string {
  if (d.dayBasis === 'working') return 'Ажлын өдрөөр тоолно.';
  if (d.dayBasis === 'calendar') return 'Хуанлийн хоногоор тоолно.';
  return 'Хэрхэн тоолохыг холбогдох байгууллагаас лавлана уу.';
}

/** Shown in place of a missing trigger: a duration without its start is unusable. */
export const CONFIRM_START = 'Хугацаа хэзээнээс тоологдож эхлэхийг холбогдох байгууллагаас заавал лавлана уу.';

/** "Зөрчлийн тухай" → "Зөрчлийн тухай хууль"; a code or the rules keep their own name. */
export function lawTitle(law: Law | undefined): string | null {
  const name = law?.nameMn?.trim();
  if (!name) return null;
  return name.endsWith('тухай') ? `${name} хууль` : name;
}

/**
 * "Зөрчлийн тухай хууль · 14.7", or "· 14.7.5" when the answer names the part
 * (the service keeps a part only when the cited text has it). The ordinal
 * word after the number ("дугаар / дүгээр зүйл") follows vowel harmony, so it
 * is left out rather than guessed.
 */
export function citationLabel(c: Citation, laws: Map<string, Law>): string {
  const title = lawTitle(c.lawId ? laws.get(c.lawId) : undefined) ?? 'Хуулийн заалт';
  if (!c.article) return title;
  return c.part ? `${title} · ${c.article}.${c.part}` : `${title} · ${c.article}`;
}

/**
 * The same label from a chunk id alone ("zorchil:14.7:p5"), for a deadline or
 * an option that names its provision by id. Given the answer's citations, an
 * id the answer cites is labelled as that citation is, with its part, so an
 * option's basis reads as the source list below it does.
 */
export function chunkLabel(chunkId: string | null | undefined, laws: Map<string, Law>,
                           cited: Citation[] = []): string | null {
  if (!chunkId) return null;
  const citation = cited.find(c => c.chunkId === chunkId);
  if (citation) return citationLabel(citation, laws);
  const [lawId, article] = chunkId.split(':');
  if (!lawId) return null;
  return citationLabel({ chunkId, lawId, article: article ?? null, part: null, quote: null, whyRelevant: null }, laws);
}

/** Only http(s) links from the data become links. */
export function safeUrl(url: string | null | undefined): string | null {
  return url && /^https?:\/\//i.test(url) ? url : null;
}

/** "2026.12.22": the day a law's text was taken from legalinfo.mn, in Ulaanbaatar. */
export function dayOf(iso: string | null | undefined): string | null {
  if (!iso) return null;
  const t = new Date(iso);
  if (Number.isNaN(t.getTime())) return null;
  // Mongolia has no daylight saving time: UTC+8 all year.
  const local = new Date(t.getTime() + 8 * 3600_000);
  const two = (n: number) => String(n).padStart(2, '0');
  return `${local.getUTCFullYear()}.${two(local.getUTCMonth() + 1)}.${two(local.getUTCDate())}`;
}

/** The newest fetch date among the laws: what "the law as of" means on this site. */
export function corpusDay(laws: Map<string, Law>): string | null {
  let newest: string | null = null;
  let newestTime = -Infinity;
  for (const law of laws.values()) {
    const t = law.fetchedAt ? new Date(law.fetchedAt).getTime() : NaN;
    if (t > newestTime) {
      newestTime = t;
      newest = law.fetchedAt ?? null;
    }
  }
  return dayOf(newest);
}
