// The Дүрэм and Торгууль tabs against a fake backend (fakeServer.ts): what
// they show of the law, how the search narrows it, what the amounts say
// about their review, and a read that failed.
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../App';
import { nearMatch } from '../books/Find';
import { fakeServer, FINES, RULES } from './fakeServer';

let server: ReturnType<typeof fakeServer>;

beforeEach(() => {
  server = fakeServer();
  vi.stubGlobal('fetch', server.fetch);
});
afterEach(() => vi.unstubAllGlobals());

function open(path: string) {
  return render(<MemoryRouter initialEntries={[path]}><AppRoutes /></MemoryRouter>);
}

describe('the tabs', () => {
  it('lead to the rules and the fines', async () => {
    const user = userEvent.setup();
    open('/');
    const nav = screen.getAllByRole('navigation', { name: 'Үндсэн цэс' })[0];
    expect(within(nav).getAllByRole('link').map(a => a.textContent)).toEqual(['Асуух', 'Дүрэм', 'Торгууль', 'Тусламж']);
    await user.click(within(nav).getByRole('link', { name: 'Дүрэм' }));
    expect(screen.getByRole('heading', { name: 'Замын хөдөлгөөний дүрэм' })).toBeInTheDocument();
    await user.click(within(nav).getByRole('link', { name: 'Торгууль' }));
    expect(screen.getByRole('heading', { name: 'Торгууль' })).toBeInTheDocument();
  });
});

describe('the rules', () => {
  it('lists every clause by chapter, in the rules’ own words, and opens one to its whole text', async () => {
    const user = userEvent.setup();
    open('/rules');
    const clauses = await screen.findAllByTestId('clause');
    expect(clauses).toHaveLength(3);
    expect(screen.getByText('Нийт заалт: 3')).toBeInTheDocument();
    expect(screen.getByRole('region', { name: 'Нэг. Нийтлэг үндэслэл' })).toBeInTheDocument();
    expect(screen.getByRole('region', { name: 'Арван хоёр. Тээврийн хэрэгслийн хурд' })).toBeInTheDocument();

    // Closed, the clause shows its first line without the number it has on its badge.
    const terms = clauses[1];
    expect(within(terms).getByText('1.2')).toBeInTheDocument();
    expect(terms).toHaveTextContent('Энэ дүрэмд хэрэглэсэн дараахь нэр томьёог');
    expect(terms).not.toHaveAttribute('open');
    await user.click(within(terms).getByText(/Энэ дүрэмд хэрэглэсэн/));
    expect(terms).toHaveAttribute('open');
    expect(terms).toHaveTextContent('1.2.2. “гарц” гэж явган зорчигч гарах хэсгийг;');

    // The link to the whole rules on legalinfo.mn, from the list of laws.
    expect(screen.getByRole('link', { name: /legalinfo\.mn/ }))
      .toHaveAttribute('href', 'https://legalinfo.mn/mn/detail?lawId=durem');
    expect(screen.getByText(/2026\.12\.20-нд авсан/)).toBeInTheDocument();
  });

  it('narrows to the clauses the search finds, whatever the case, and marks the words', async () => {
    const user = userEvent.setup();
    open('/rules');
    await screen.findAllByTestId('clause');
    await user.type(screen.getByLabelText('Дүрмээс хайх'), 'ГАРЦ');
    await waitFor(() => expect(screen.getAllByTestId('clause')).toHaveLength(1));
    expect(screen.getByText('Олдсон заалт: 1')).toBeInTheDocument();
    // The line that matched is the one shown, not the clause's first line, and an item keeps its number.
    const summary = screen.getByTestId('clause').querySelector('summary')!;
    expect(summary).toHaveTextContent('1.2.2. “гарц” гэж явган зорчигч гарах хэсгийг;');
    expect(within(summary).getByText('гарц', { selector: 'mark' })).toBeInTheDocument();

    await user.clear(screen.getByLabelText('Дүрмээс хайх'));
    await user.type(screen.getByLabelText('Дүрмээс хайх'), 'нисдэг тэрэг');
    await waitFor(() => expect(screen.getByText('Тохирох заалт олдсонгүй.')).toBeInTheDocument());
  });

  it('shows one chapter when one is chosen, from a list in the page, by its number and name', async () => {
    const user = userEvent.setup();
    open('/rules');
    await screen.findAllByTestId('clause');
    const filter = screen.getByRole('button', { name: 'Бүлэг Бүх бүлэг' });
    expect(filter).toHaveAttribute('aria-expanded', 'false');
    await user.click(filter);
    expect(filter).toHaveAttribute('aria-expanded', 'true');
    const list = screen.getByRole('listbox', { name: 'Бүлэг' });
    expect(within(list).getAllByRole('option').map(o => o.textContent))
      .toEqual(['Бүх бүлэг', '1Нийтлэг үндэслэл', '12Тээврийн хэрэгслийн хурд']);
    expect(within(list).getByRole('option', { name: 'Бүх бүлэг' })).toHaveAttribute('aria-selected', 'true');

    await user.click(within(list).getByRole('option', { name: /Тээврийн хэрэгслийн хурд/ }));
    expect(screen.queryByRole('listbox')).not.toBeInTheDocument();
    expect(filter).toHaveFocus();
    expect(filter).toHaveAccessibleName('Бүлэг 12 Тээврийн хэрэгслийн хурд');
    expect(screen.getAllByTestId('clause')).toHaveLength(1);
    expect(screen.getByTestId('clause')).toHaveTextContent('12.1');
  });

  it('chooses a chapter from the keyboard, and closes the list on Escape or a tap outside it', async () => {
    const user = userEvent.setup();
    open('/rules');
    await screen.findAllByTestId('clause');
    const filter = screen.getByRole('button', { name: 'Бүлэг Бүх бүлэг' });
    filter.focus();
    await user.keyboard('{ArrowDown}');
    const list = screen.getByRole('listbox');
    expect(list).toHaveFocus();
    await user.keyboard('{ArrowDown}');
    expect(list.getAttribute('aria-activedescendant')).toBe(within(list).getAllByRole('option')[1].id);
    await user.keyboard('{Enter}');
    expect(filter).toHaveAccessibleName('Бүлэг 1 Нийтлэг үндэслэл');
    expect(screen.getAllByTestId('clause')).toHaveLength(2);

    await user.click(filter);
    await user.keyboard('{End}{Escape}');
    expect(screen.queryByRole('listbox')).not.toBeInTheDocument();
    expect(filter).toHaveFocus();
    expect(screen.getAllByTestId('clause')).toHaveLength(2);

    await user.click(filter);
    await user.click(screen.getByRole('heading', { name: 'Замын хөдөлгөөний дүрэм' }));
    expect(screen.queryByRole('listbox')).not.toBeInTheDocument();
    expect(screen.getAllByTestId('clause')).toHaveLength(2);
  });

  it('says so when the rules could not be read, and reads them again on request', async () => {
    server.state.rules = null;
    const user = userEvent.setup();
    open('/rules');
    expect(await screen.findByRole('alert')).toHaveTextContent('Мэдээллийг уншиж чадсангүй.');
    server.state.rules = RULES;
    await user.click(screen.getByRole('button', { name: 'Дахин оролдох' }));
    expect(await screen.findAllByTestId('clause')).toHaveLength(3);
  });
});

describe('the fines', () => {
  it('lists the parts with the backend’s amounts, for a person first, and says they are estimates', async () => {
    const user = userEvent.setup();
    open('/fines');
    const parts = await screen.findAllByTestId('fine');
    expect(parts).toHaveLength(2);
    expect(screen.getByText('1 нэгж = 1,000 ₮')).toBeInTheDocument();
    expect(screen.getByTestId('fines-note')).toHaveTextContent('автоматаар уншиж тооцоолсон');
    expect(screen.getByTestId('fines-note')).toHaveTextContent('Эцсийн хэмжээг эрх бүхий албан тушаалтан');

    expect(within(parts[0]).getByText('14.7.3')).toBeInTheDocument();
    expect(parts[0]).toHaveTextContent('400,000 ₮');
    // Part 55 names a person and a legal entity: the row shows the person's amount.
    expect(within(parts[1]).getByText('14.7.55')).toBeInTheDocument();
    expect(parts[1]).toHaveTextContent('20,000 ₮');
    expect(parts[1]).toHaveTextContent('Хувь хүн · Тооцоолсон');

    await user.click(within(parts[0]).getByText(/Согтууруулах ундаа/));
    const sanction = within(parts[0]).getByTestId('sanction');
    expect(sanction).toHaveTextContent('Хувь хүн · 14.7.3.1');
    expect(sanction).toHaveTextContent('400,000 ₮ (400 нэгж)');
    expect(sanction).toHaveTextContent('Жолоодох эрх хасах: 12 сар (1 жил)');
    expect(sanction).toHaveTextContent('Тооцоолсон, хянагдаагүй');
    expect(parts[0]).toHaveTextContent('3.1.тээврийн хэрэгсэл жолоодсон бол');

    await user.click(within(parts[1]).getByText(/Жолоодох эрхгүй/));
    expect(within(parts[1]).getAllByTestId('sanction').map(li => li.textContent)).toEqual([
      expect.stringContaining('Хувь хүн'),
      expect.stringContaining('Хуулийн этгээд'),
    ]);
    expect(within(parts[1]).getAllByTestId('sanction')[1]).toHaveTextContent('200,000 ₮ (200 нэгж)');
  });

  it('narrows to the parts the search finds', async () => {
    const user = userEvent.setup();
    open('/fines');
    await screen.findAllByTestId('fine');
    await user.type(screen.getByLabelText('Торгуулиас хайх'), 'согтууруулах');
    await waitFor(() => expect(screen.getAllByTestId('fine')).toHaveLength(1));
    expect(screen.getByTestId('fine')).toHaveTextContent('14.7.3');
  });

  it('lists each article in the filter by its number and its title without the number', async () => {
    const user = userEvent.setup();
    open('/fines');
    await screen.findAllByTestId('fine');
    await user.click(screen.getByRole('button', { name: 'Зүйл Бүх зүйл' }));
    expect(within(screen.getByRole('listbox', { name: 'Зүйл' })).getAllByRole('option').map(o => o.textContent))
      .toEqual(['Бүх зүйл', '14.7Замын хөдөлгөөний аюулгүй байдлын тухай хууль зөрчих']);
  });

  it('behind the review gate with nothing signed off, shows the text and says no amount is confirmed yet', async () => {
    server.state.fines = {
      ...FINES, gated: true,
      articles: FINES.articles!.map(a => ({ ...a, parts: a.parts!.map(p => ({ ...p, sanctions: [] })) })),
    };
    open('/fines');
    const parts = await screen.findAllByTestId('fine');
    expect(screen.getByTestId('fines-note')).toHaveTextContent('баталгаажуулсан дүн одоогоор алга');
    expect(parts[0]).toHaveTextContent('Баталгаажаагүй');
    expect(parts[0]).not.toHaveTextContent('₮');
  });

  it('says signed-off amounts are signed off', async () => {
    server.state.fines = {
      ...FINES, gated: true,
      articles: FINES.articles!.map(a => ({
        ...a, parts: a.parts!.map(p => ({ ...p, sanctions: p.sanctions!.map(s => ({ ...s, verified: true })) })),
      })),
    };
    open('/fines');
    const parts = await screen.findAllByTestId('fine');
    expect(screen.getByTestId('fines-note')).toHaveTextContent('Зөвхөн эрх бүхий албан тушаалтан хянаж баталгаажуулсан');
    expect(parts[1]).toHaveTextContent('Хувь хүн');
    expect(parts[1]).not.toHaveTextContent('Тооцоолсон');
  });
});

describe('a closed row', () => {
  const LONG = '1.2.29. “төмөр замын гарам” гэж төмөр замтай нэг түвшинд огтлолцсон замын хэсгийг хэлэх бөгөөд гэрлэн дохиогоор тоноглосон байж болно';

  it('starts a long line a few words before a match far in', () => {
    const near = nearMatch(LONG, 'Гэрлэн  дохио');
    expect(near.startsWith('…')).toBe(true);
    expect(near.endsWith('байж болно')).toBe(true);
    expect(near.toLowerCase().indexOf('гэрлэн дохио')).toBeLessThan(20);
    expect(LONG.endsWith(near.slice(1))).toBe(true);
  });

  it('keeps a line whose match is near the start, and any line without a search', () => {
    expect(nearMatch(LONG, 'төмөр')).toBe(LONG);
    expect(nearMatch(LONG, '')).toBe(LONG);
    expect(nearMatch('богино мөр', 'мөр')).toBe('богино мөр');
  });
});
