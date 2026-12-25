// The frequent questions' answers against the fake backend (fakeServer.ts):
// a qa account writes one, an official who did not write it approves the
// text they read, an approved answer the law changed under goes back to
// draft, and the tester says what a question would meet.
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../App';
import { CODE, FAQ_OWN, fakeServer } from './fakeServer';

const QA = { username: 'dev1', displayName: 'Хөгжүүлэгч', role: 'qa', password: 'pw' };
const OFFICIAL = { username: 'bat', displayName: 'Бат', role: 'official', password: 'pw' };

let server: ReturnType<typeof fakeServer>;
afterEach(() => vi.unstubAllGlobals());

async function openAs(account: typeof QA) {
  server = fakeServer({ ...account });
  vi.stubGlobal('fetch', server.fetch);
  const user = userEvent.setup();
  render(<MemoryRouter initialEntries={['/review/faq']}><AppRoutes /></MemoryRouter>);
  await user.type(await screen.findByLabelText('Нэвтрэх нэр'), account.username);
  await user.type(screen.getByLabelText('Нууц үг'), 'pw');
  await user.click(screen.getByRole('button', { name: 'Үргэлжлүүлэх' }));
  await user.type(await screen.findByLabelText('6 оронтой код'), CODE);
  await user.click(screen.getByRole('button', { name: 'Нэвтрэх' }));
  await screen.findAllByTestId('faq');
  return user;
}

const card = (question: string) => screen.getByRole('listitem', { name: question });
const dialog = () => screen.getByRole('dialog');

describe('frequent questions', () => {
  it('lets a qa account write a draft from the question, its wordings, the answer and its provisions', async () => {
    const user = await openAs(QA);
    // Not of either review kind; nothing here for qa to approve or retire.
    expect(screen.queryByRole('combobox', { name: 'Төрөл' })).toBeNull();
    expect(screen.getByRole('link', { name: 'Түгээмэл асуулт' })).toHaveAttribute('aria-current', 'page');
    expect(screen.queryByRole('button', { name: 'Батлах' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Цуцлах' })).toBeNull();

    await user.click(screen.getByRole('button', { name: 'Шинэ хариулт' }));
    const d = within(dialog());
    await user.type(d.getByLabelText(/^Асуулт/), 'В ангиллаар юу жолоодох вэ?');
    await user.type(d.getByLabelText(/^Өөр хэлбэрээр/), 'b angilal ymar mashin{Enter}{Enter}Б ангилал юу вэ?');
    await user.type(d.getByLabelText(/^Хариулт/), 'Суудлын автомашин.');
    await user.click(d.getByRole('button', { name: 'Хадгалах' }));
    expect(await d.findByRole('alert')).toHaveTextContent('дор хаяж нэг хуулийн заалт');

    // Enter searches; it does not save the form.
    await user.type(d.getByLabelText('Заалт хайх'), 'ангилал{Enter}');
    await user.click(await d.findByRole('button', { name: 'Замын хөдөлгөөний дүрмийн 2.1 нэмэх' }));
    expect(d.getByRole('button', { name: 'Замын хөдөлгөөний дүрмийн 2.1 нэмэх' })).toBeDisabled();
    expect(within(d.getByRole('list', { name: 'Сонгосон заалт' })).getByText(/2\.1/)).toBeInTheDocument();
    expect(server.posts().filter(c => c.path === '/api/review/faq')).toHaveLength(0);
    await user.click(d.getByRole('button', { name: 'Хадгалах' }));

    await screen.findByRole('status');
    const sent = server.posts().find(c => c.path === '/api/review/faq')!.body;
    expect(sent).toEqual({ question: 'В ангиллаар юу жолоодох вэ?', wordings: ['b angilal ymar mashin', 'Б ангилал юу вэ?'],
                           answer: 'Суудлын автомашин.', chunkIds: ['durem:2.1'] });
    const mine = card('В ангиллаар юу жолоодох вэ?');
    expect(within(mine).getByTestId('faq-state')).toHaveTextContent('Ноорог');
    expect(mine).toHaveTextContent('Өөр хэлбэрээр: b angilal ymar mashin · Б ангилал юу вэ?');
    expect(mine).toHaveTextContent('Албан тушаалтан батлахыг хүлээж байна.');
  });

  it('lets an official approve the text they read, never their own', async () => {
    const user = await openAs(OFFICIAL);
    const draft = card('Б ангиллын үнэмлэхээр ямар машин жолоодох вэ?');
    await user.click(within(draft).getByRole('button', { name: 'Батлах' }));
    // The text as it will be served, with the law it cites, read once more.
    expect(within(dialog()).getByText('Б ангиллаар суудлын автомашин жолоодно.')).toBeInTheDocument();
    expect(dialog().querySelector('blockquote')).toHaveTextContent('“B” ангилал');
    await user.click(within(dialog()).getByRole('button', { name: 'Батлах' }));

    await waitFor(() => expect(within(card('Б ангиллын үнэмлэхээр ямар машин жолоодох вэ?')).getByTestId('faq-state'))
      .toHaveTextContent('Батлагдсан · иргэдэд өгч байна'));
    const approve = server.posts().find(c => c.path === '/api/review/faq/1/approve')!;
    expect(approve.body).toEqual({ writtenAt: '2026-12-23T01:00:00.000+00:00' });

    // Their own draft: no button, and the server says why if asked anyway.
    await user.click(screen.getByRole('button', { name: 'Шинэ хариулт' }));
    const d = within(dialog());
    await user.type(d.getByLabelText(/^Асуулт/), 'Миний асуулт энэ вэ?');
    await user.type(d.getByLabelText(/^Хариулт/), 'Миний хариулт.');
    await user.type(d.getByLabelText('Заалт хайх'), 'согтуу{Enter}');
    await user.click(await d.findByRole('button', { name: /14\.7 .* нэмэх/ }));
    await user.click(d.getByRole('button', { name: 'Хадгалах' }));
    const own = await screen.findByRole('listitem', { name: 'Миний асуулт энэ вэ?' });
    expect(within(own).queryByRole('button', { name: 'Батлах' })).toBeNull();
    expect(own).toHaveTextContent('Өөрийн бичсэн эсвэл сүүлд зассан хариултыг өөр албан тушаалтан батална.');
  });

  it('shows the server refusing an approval of text changed since it was read', async () => {
    const user = await openAs(OFFICIAL);
    server.replies.push({ status: 409, body: { message: FAQ_OWN } });
    await user.click(within(card('Б ангиллын үнэмлэхээр ямар машин жолоодох вэ?')).getByRole('button', { name: 'Батлах' }));
    await user.click(within(dialog()).getByRole('button', { name: 'Батлах' }));
    expect(await within(dialog()).findByRole('alert')).toHaveTextContent(FAQ_OWN);
  });

  it('says an approved answer the law changed under is not served, and sends it back to draft', async () => {
    const user = await openAs(QA);
    const stale = card('Үнэмлэх хэдэн жил хүчинтэй вэ?');
    expect(within(stale).getByTestId('faq-state')).toHaveTextContent('Батлагдсан · өгөхгүй байна');
    expect(stale).toHaveTextContent('иш татсан заалтын бичвэр өөрчлөгдсөн');
    await user.click(within(stale).getByRole('button', { name: 'Ноорог болгох' }));
    await waitFor(() => expect(within(card('Үнэмлэх хэдэн жил хүчинтэй вэ?')).getByTestId('faq-state'))
      .toHaveTextContent('Ноорог'));
    expect(server.posts().map(c => c.path)).toContain('/api/review/faq/3/reopen');

    await user.click(within(card('Үнэмлэх хэдэн жил хүчинтэй вэ?')).getByRole('button', { name: 'Түүх' }));
    expect(await screen.findByRole('list', { name: 'Хариултын түүх' })).toHaveTextContent('Ноорог болгосон · Хөгжүүлэгч');
  });

  it('edits the version on screen and makes an approved answer a draft again', async () => {
    const user = await openAs(QA);
    await user.click(within(card('Согтуу жолоодвол ямар шийтгэлтэй вэ?')).getByRole('button', { name: 'Засах' }));
    const d = within(dialog());
    expect(d.getByLabelText(/^Өөр хэлбэрээр/)).toHaveValue('Архи уугаад машин барьвал?');
    expect(dialog()).toHaveTextContent('дахин ноорог болж');
    await user.type(d.getByLabelText(/^Хариулт/), ' Баривчилж болно.');
    await user.click(d.getByRole('button', { name: 'Хадгалах' }));
    await waitFor(() => expect(within(card('Согтуу жолоодвол ямар шийтгэлтэй вэ?')).getByTestId('faq-state'))
      .toHaveTextContent('Ноорог'));
    const put = server.calls.find(c => c.method === 'PUT')!;
    expect(put.path).toBe('/api/review/faq/2');
    expect(put.body).toMatchObject({ answer: 'Жолоодох эрхийг хасч, торгоно. Баривчилж болно.',
                                     writtenAt: '2026-12-23T01:00:00.000+00:00' });
  });

  it('tests a question: which answer it would get, and why not the others', async () => {
    const user = await openAs(QA);
    await user.type(screen.getByLabelText('Туршиж үзэх асуулт'), 'b angilal ymar mashin');
    await user.click(screen.getByRole('button', { name: 'Турших' }));
    const match = await screen.findByTestId('match');
    expect(match).toHaveTextContent('Загварын оронд «Согтуу жолоодвол ямар шийтгэлтэй вэ?» хариултыг шууд өгнө.');
    expect(match).toHaveTextContent('Хайсан хэлбэр: Б angilal ymar mashin');
    expect(match).toHaveTextContent('0.95');
    expect(match).toHaveTextContent('Батлагдаагүй');

    // Near, not near enough to serve unasked: the citizen is offered its question.
    await user.clear(screen.getByLabelText('Туршиж үзэх асуулт'));
    await user.type(screen.getByLabelText('Туршиж үзэх асуулт'), 'Ойр асуулт: согтуу байхад баригдвал юу болох вэ?');
    await user.click(screen.getByRole('button', { name: 'Турших' }));
    await waitFor(() => expect(screen.getByTestId('match')).toHaveTextContent(
      '«Согтуу жолоодвол ямар шийтгэлтэй вэ?» асуултыг иргэнд санал болгоно: сонговол түүний хариултыг өгч, '
      + 'сонгохгүй бол загвар хариулна.'));
    expect(screen.getByTestId('match')).toHaveTextContent('0.85');
    expect(screen.getByTestId('match')).toHaveTextContent('Асуултыг нь иргэнд санал болгоно');

    await user.clear(screen.getByLabelText('Туршиж үзэх асуулт'));
    await user.type(screen.getByLabelText('Туршиж үзэх асуулт'), 'C ангиллаар юу жолоодох вэ?');
    await user.click(screen.getByRole('button', { name: 'Турших' }));
    await waitFor(() => expect(screen.getByTestId('match')).toHaveTextContent('Түгээмэл хариулт өгөхгүй'));
    expect(screen.getByTestId('match')).toHaveTextContent('Ангилал эсвэл тоо таарахгүй');
  });
});
