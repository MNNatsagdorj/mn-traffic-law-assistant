import { describe, expect, it } from 'vitest';
import type { Deadline, Law, Penalty } from '../api/chat';
import {
  chunkLabel, citationLabel, corpusDay, dayBasisNote, dayOf, deadlineKind, deadlineSpan, detentionTerm, fineMnt,
  fineUnits, grouped, lawTitle, licenceTerm, safeUrl, subjectLabel,
} from '../lib/format';

const penalty = (p: Partial<Penalty>): Penalty => ({
  unitsMin: null, unitsMax: null, mntMin: null, mntMax: null, licenceDeprived: false, licenceMonthsMin: null,
  licenceMonthsMax: null, detentionDaysMin: null, detentionDaysMax: null, subject: null, verified: false, ...p,
});
const deadline = (d: Partial<Deadline>): Deadline => ({
  id: 1, kind: 'appeal', value: 5, unit: 'day', dayBasis: 'calendar', triggerEventMn: null, consequenceMn: null,
  chunkId: null, ...d,
});
const law = (id: string, nameMn: string | null, fetchedAt: string | null = null): Law =>
  ({ id, nameMn, sourceUrl: null, fetchedAt });
const LAWS = new Map([
  ['zorchil', law('zorchil', 'Зөрчлийн тухай', '2026-12-21T16:30:00.000+00:00')],
  ['durem', law('durem', ' Замын хөдөлгөөний дүрэм ', '2026-12-20T03:00:00Z')],
  ['avliga', law('avliga', null, 'not a date')],
]);

describe('amounts', () => {
  it('groups thousands the same way in every browser', () => {
    expect([0, 999, 1000, 400000, 12345678].map(grouped)).toEqual(['0', '999', '1,000', '400,000', '12,345,678']);
  });

  it('writes a fine as the range the law states', () => {
    expect(fineMnt(penalty({ mntMin: 400000, mntMax: 400000 }))).toBe('400,000 ₮');
    expect(fineMnt(penalty({ mntMin: 20000, mntMax: 100000 }))).toBe('20,000–100,000 ₮');
    expect(fineMnt(penalty({ mntMax: 100000 }))).toBe('100,000 ₮ хүртэл');
    expect(fineMnt(penalty({ mntMin: 20000 }))).toBe('хамгийн багадаа 20,000 ₮');
    expect(fineMnt(penalty({ unitsMin: 400, unitsMax: 400 }))).toBeNull();
    expect(fineUnits(penalty({ unitsMin: 400, unitsMax: 400 }))).toBe('400 нэгж');
    expect(fineUnits(penalty({}))).toBeNull();
  });

  it('writes the licence term, including a law that names none', () => {
    expect(licenceTerm(penalty({ licenceMonthsMin: 12, licenceMonthsMax: 12 }))).toBeNull();
    expect(licenceTerm(penalty({ licenceDeprived: true, licenceMonthsMin: 12, licenceMonthsMax: 12 }))).toBe('12 сар (1 жил)');
    expect(licenceTerm(penalty({ licenceDeprived: true, licenceMonthsMin: 6, licenceMonthsMax: 24 }))).toBe('6–24 сар (2 жил)');
    expect(licenceTerm(penalty({ licenceDeprived: true, licenceMonthsMax: 6 }))).toBe('6 сар хүртэл');
    expect(licenceTerm(penalty({ licenceDeprived: true, licenceMonthsMin: 3 }))).toBe('хамгийн багадаа 3 сар');
    expect(licenceTerm(penalty({ licenceDeprived: true }))).toBe('Хугацааг хуульд заагаагүй');
  });

  it('writes detention in days and names whom the amount is for', () => {
    expect(detentionTerm(penalty({ detentionDaysMin: 7, detentionDaysMax: 30 }))).toBe('7–30 хоног');
    expect(detentionTerm(penalty({}))).toBeNull();
    expect(subjectLabel('legal_entity')).toBe('Хуулийн этгээд');
    expect(subjectLabel('unknown')).toBeNull();
    expect(subjectLabel(null)).toBeNull();
  });
});

describe('deadlines', () => {
  it('keeps the day basis in the words', () => {
    expect(deadlineSpan(deadline({ dayBasis: 'working' }))).toBe('ажлын 5 өдөр');
    expect(deadlineSpan(deadline({ dayBasis: 'calendar', value: 15 }))).toBe('хуанлийн 15 хоног');
    expect(deadlineSpan(deadline({ dayBasis: null, value: 3 }))).toBe('3 хоног');
    expect(deadlineSpan(deadline({ unit: 'week', value: 2 }))).toBe('2 долоо хоног');
    expect(deadlineSpan(deadline({ unit: 'month', value: 1, dayBasis: 'working' }))).toBe('1 сар (ажлын өдрөөр)');
    expect(deadlineSpan(deadline({ unit: 'year', value: 1 }))).toBe('1 жил');
  });

  it('says how the days are counted, or that it is not known', () => {
    expect(dayBasisNote(deadline({ dayBasis: 'working' }))).toBe('Ажлын өдрөөр тоолно.');
    expect(dayBasisNote(deadline({ dayBasis: 'calendar' }))).toBe('Хуанлийн хоногоор тоолно.');
    expect(dayBasisNote(deadline({ dayBasis: null }))).toContain('лавлана уу');
  });

  it('names what the clock is for', () => {
    expect(deadlineKind('pay_fine')).toBe('Торгууль төлөх');
    expect(deadlineKind('other')).toBe('Хугацаа');
    expect(deadlineKind(null)).toBe('Хугацаа');
  });
});

describe('provisions', () => {
  it('names a law as people do', () => {
    expect(lawTitle(LAWS.get('zorchil'))).toBe('Зөрчлийн тухай хууль');
    expect(lawTitle(LAWS.get('durem'))).toBe('Замын хөдөлгөөний дүрэм');
    expect(lawTitle(LAWS.get('avliga'))).toBeNull();
    expect(lawTitle(undefined)).toBeNull();
  });

  it('labels a citation by law and article, with or without the list of laws', () => {
    const c = { chunkId: 'zorchil:14.7:p7', lawId: 'zorchil', article: '14.7', part: null, quote: null, whyRelevant: null };
    expect(citationLabel(c, LAWS)).toBe('Зөрчлийн тухай хууль · 14.7');
    expect(citationLabel(c, new Map())).toBe('Хуулийн заалт · 14.7');
    expect(citationLabel({ ...c, article: null }, LAWS)).toBe('Зөрчлийн тухай хууль');
    // The part the answer names: a chunk of a long article holds several.
    expect(citationLabel({ ...c, part: '9' }, LAWS)).toBe('Зөрчлийн тухай хууль · 14.7.9');
    expect(citationLabel({ ...c, part: '5.3' }, LAWS)).toBe('Зөрчлийн тухай хууль · 14.7.5.3');
    expect(citationLabel({ ...c, article: null, part: '9' }, LAWS)).toBe('Зөрчлийн тухай хууль');
    expect(chunkLabel('zorchil:14.7:p7', LAWS)).toBe('Зөрчлийн тухай хууль · 14.7');
    expect(chunkLabel('avliga:2¹', LAWS)).toBe('Хуулийн заалт · 2¹');
    expect(chunkLabel('durem', LAWS)).toBe('Замын хөдөлгөөний дүрэм');
    expect(chunkLabel(null, LAWS)).toBeNull();
    expect(chunkLabel('', LAWS)).toBeNull();
    // An id the answer cites is labelled as its citation is, with the part named.
    const cited = [{ ...c, part: '9' }];
    expect(chunkLabel('zorchil:14.7:p7', LAWS, cited)).toBe('Зөрчлийн тухай хууль · 14.7.9');
    expect(chunkLabel('zorchil:14.7:p8', LAWS, cited)).toBe('Зөрчлийн тухай хууль · 14.7');
  });

  it('makes a link only of an http address', () => {
    expect(safeUrl('https://legalinfo.mn/mn/detail?lawId=1')).toBe('https://legalinfo.mn/mn/detail?lawId=1');
    expect(safeUrl('HTTP://legalinfo.mn')).toBe('HTTP://legalinfo.mn');
    for (const bad of ['javascript:alert(1)', ' https://x', '//legalinfo.mn', 'data:text/html,x', '', null, undefined]) {
      expect(safeUrl(bad)).toBeNull();
    }
  });

  it('dates the text by the day in Ulaanbaatar', () => {
    expect(dayOf('2026-12-21T16:30:00.000+00:00')).toBe('2026.12.22');
    expect(dayOf('2026-12-21T15:59:59Z')).toBe('2026.12.21');
    expect(dayOf('2026-01-05T00:00:00+08:00')).toBe('2026.01.05');
    expect(dayOf('not a date')).toBeNull();
    expect(dayOf(null)).toBeNull();
    // The newest text among the laws; one with no usable date does not count.
    expect(corpusDay(LAWS)).toBe('2026.12.22');
    expect(corpusDay(new Map())).toBeNull();
  });
});
