// The citizen site against a fake backend (fakeServer.ts): asking, what is
// shown while the backend works, the answer card, every way of getting no
// answer, and the help page.
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { MESSAGES, type Answer } from '../api/chat';
import { AppRoutes } from '../App';
import { CONFIRM_START } from '../lib/format';
import { ANSWER, DISCLAIMER, fakeServer, HITS, LAWS, REFUSAL, REVIEWED } from './fakeServer';

let server: ReturnType<typeof fakeServer>;

beforeEach(() => {
  server = fakeServer();
  vi.stubGlobal('fetch', server.fetch);
});
afterEach(() => vi.unstubAllGlobals());

function open(path = '/') {
  return render(<MemoryRouter initialEntries={[path]}><AppRoutes /></MemoryRouter>);
}

type User = ReturnType<typeof userEvent.setup>;
const button = (name: RegExp | string) => screen.getByRole('button', { name });
const QUESTION = 'Согтуугаар жолоо барьсан бол ямар хариуцлага хүлээх вэ?';

/** Asks from the first page. */
async function askFirst(user: User, text = QUESTION) {
  await user.type(screen.getByLabelText('Нөхцөл байдлаа бичих'), text);
  await user.click(button('Асуух'));
}

/** The backend sends its answer for the question asked last. */
async function answerWith(answer: Answer) {
  await act(async () => server.stream().answer(answer));
  return screen.findByTestId('answer');
}

async function expectAlert(message: string) {
  await waitFor(() => expect(screen.getByRole('alert')).toHaveTextContent(message));
}

describe('asking', () => {
  it('sends the question, shows what the backend is doing, and shows no answer before it is checked', async () => {
    const user = userEvent.setup();
    open();
    expect(screen.getByRole('heading', { name: 'Ямар нөхцөлд орсон бэ?' })).toBeInTheDocument();
    await askFirst(user, `  ${QUESTION}  `);

    expect(server.questions()).toHaveLength(1);
    const call = server.questions()[0];
    expect(call.method).toBe('POST');
    expect(call.body).toEqual({ text: QUESTION });
    expect(call.headers['content-type']).toBe('application/json');

    expect(screen.getByText(QUESTION)).toBeInTheDocument();
    expect(screen.getByText('Асуултыг хүлээн авлаа')).toBeInTheDocument();
    expect(screen.getByRole('status')).toHaveTextContent('Хариулт бэлтгэж байна.');

    await act(async () => server.stream().progress('Хууль тогтоомжоос хайж байна'));
    await screen.findByText('Хууль тогтоомжоос хайж байна');
    // A second search is the same step, not a second line.
    await act(async () => server.stream().progress('Хууль тогтоомжоос хайж байна'));
    await act(async () => server.stream().raw('event: progress\r\ndata: {"step":"Хариултыг шалгаж байна"}\r\n\r\n'));
    await screen.findByText('Хариултыг шалгаж байна');
    expect(screen.getAllByText('Хууль тогтоомжоос хайж байна')).toHaveLength(1);
    expect(screen.queryByTestId('answer')).toBeNull();

    const card = await answerWith(ANSWER);
    expect(card).toHaveTextContent(ANSWER.situationSummary!);
    expect(screen.getByRole('status')).toHaveTextContent('Хариулт бэлэн боллоо.');
    expect(screen.queryByText('Асуултыг хүлээн авлаа')).toBeNull();
    // The reader is released once the answer is in.
    expect(server.stream().state.cancelled).toBe(true);
    // The field under the thread takes the next question.
    expect(screen.getByLabelText('Асуулт')).toHaveAttribute('placeholder', 'Өөр асуулт байна уу?');
  });

  it('types out the answer as the model writes it, and puts the checked answer in its place', async () => {
    const user = userEvent.setup();
    open();
    await askFirst(user);
    await act(async () => server.stream().progress('Хууль тогтоомжоос хайж байна'));
    await act(async () => server.stream().progress('Хариултыг бичиж байна'));
    // What the backend sends is all of it so far; one with nothing written is not shown.
    await act(async () => server.stream().draft({ situationSummary: ' ', immediateSteps: [], options: [] }));
    expect(screen.queryByTestId('draft')).toBeNull();
    await act(async () => server.stream().draft({ situationSummary: 'Согтуугаар жолоодсон нь', immediateSteps: [], options: [] }));

    const draft = await screen.findByTestId('draft');
    // Typed out, not set down at once.
    expect(draft).not.toHaveTextContent('Согтуугаар жолоодсон нь');
    await waitFor(() => expect(draft).toHaveTextContent('Согтуугаар жолоодсон нь'));
    expect(draft).toHaveAttribute('aria-busy', 'true');
    expect(draft).toHaveTextContent('Тоо, хугацааг хуулийн заалттай тулгаж шалгасны дараа харуулна');
    // Under the step it is at; the steps done give it their place.
    expect(screen.getByText('Хариултыг бичиж байна')).toBeInTheDocument();
    expect(screen.queryByText('Асуултыг хүлээн авлаа')).toBeNull();

    await act(async () => server.stream().draft({
      situationSummary: 'Согтуугаар жолоодсон нь зөрчил болно.',
      immediateSteps: ['Шийтгэлийн хуудсаа авна.'],
      options: [{ labelMn: 'Гомдол гаргах', descriptionMn: null, costMn: null }, { labelMn: ' ' }],
    }));
    // The typing goes on to where the model is, the caret at its end.
    await waitFor(() => expect(within(draft).getByText('Гомдол гаргах')).toBeInTheDocument(), { timeout: 3000 });
    expect(draft).toHaveTextContent('Согтуугаар жолоодсон нь зөрчил болно.');
    expect(within(draft).getByRole('heading', { name: 'Одоо хийх зүйл' })).toBeInTheDocument();
    expect(within(draft).getByText('Шийтгэлийн хуудсаа авна.')).toBeInTheDocument();
    expect(within(draft).getAllByRole('listitem')).toHaveLength(2);
    expect(draft.querySelectorAll('.caret')).toHaveLength(1);
    expect(within(draft).getByText('Гомдол гаргах').querySelector('.caret')).not.toBeNull();
    expect(screen.queryByTestId('answer')).toBeNull();

    const card = await answerWith(ANSWER);
    expect(card).toHaveTextContent(ANSWER.situationSummary!);
    expect(screen.queryByTestId('draft')).toBeNull();
  });

  it('shows a draft whole at once under reduced motion', async () => {
    vi.stubGlobal('matchMedia', (query: string) => ({ matches: query.includes('reduce'), addEventListener() {}, removeEventListener() {} }));
    const user = userEvent.setup();
    open();
    await askFirst(user);
    await act(async () => server.stream().draft({ situationSummary: 'Согтуугаар жолоодсон нь зөрчил болно.', immediateSteps: [], options: [] }));
    const draft = await screen.findByTestId('draft');
    expect(draft).toHaveTextContent('Согтуугаар жолоодсон нь зөрчил болно.');
  });

  it('shows the place of a question waiting its turn as one line that counts down', async () => {
    const user = userEvent.setup();
    open();
    await askFirst(user);

    await act(async () => server.stream().progress('Дараалалд хүлээж байна: таны өмнө 2 асуулт байна'));
    await screen.findByText('Дараалалд хүлээж байна: таны өмнө 2 асуулт байна');
    await act(async () => server.stream().progress('Дараалалд хүлээж байна: таны өмнө 1 асуулт байна'));
    await screen.findByText('Дараалалд хүлээж байна: таны өмнө 1 асуулт байна');
    expect(screen.queryByText('Дараалалд хүлээж байна: таны өмнө 2 асуулт байна')).toBeNull();
    // Its turn came: the wait stays as a step done, the work follows it.
    await act(async () => server.stream().progress('Хууль тогтоомжоос хайж байна'));
    await screen.findByText('Хууль тогтоомжоос хайж байна');
    expect(screen.getByText('Дараалалд хүлээж байна: таны өмнө 1 асуулт байна')).toBeInTheDocument();
  });

  it('shows what the search found while the answer is written, as the law\'s text, and keeps it under a refusal', async () => {
    const user = userEvent.setup();
    open();
    await askFirst(user);
    await act(async () => server.stream().progress('Хууль тогтоомжоос хайж байна'));
    // Hits without an id or a text are not shown.
    await act(async () => server.stream().found([...HITS, { chunkId: 'durem:9.9', text: ' ' }, { text: 'x' }]));

    const found = await screen.findByTestId('found');
    expect(found).toHaveAccessibleName('Хайлтаар олдсон заалтууд');
    expect(found).toHaveTextContent('Хариулт бэлэн болтол уншиж болно.');
    expect(found).toHaveTextContent('Энэ нь хариулт биш');
    expect(screen.queryByTestId('answer')).toBeNull();
    const rows = within(found).getAllByTestId('found-provision');
    expect(rows).toHaveLength(2);
    expect(rows[0]).toHaveTextContent('Зөрчлийн тухай хууль · 14.7');
    expect(rows[1]).toHaveTextContent('Замын хөдөлгөөний дүрэм · 3.5');
    // The chapter line kept for the search is not part of the text shown.
    expect(rows[1]).not.toHaveTextContent('Гурав. Жолоочийн үүрэг >');
    await user.click(within(rows[1]).getByText('Замын хөдөлгөөний дүрэм · 3.5'));
    expect(rows[1]).toHaveAttribute('open');
    expect(rows[1].querySelector('blockquote')?.textContent).toMatch(/^3\.5\. Зам тээврийн осолд холбогдсон жолооч/);
    expect(within(rows[1]).getByRole('link', { name: /legalinfo\.mn/ }))
        .toHaveAttribute('href', 'https://legalinfo.mn/mn/detail?lawId=durem');

    // No answer came: what was found is still there, all of it.
    await answerWith(REFUSAL);
    const after = screen.getByTestId('found');
    expect(after).toHaveAccessibleName('Хайлтаар олдсон заалтууд');
    expect(after).not.toHaveTextContent('Хариулт бэлэн болтол');
    expect(within(after).getAllByTestId('found-provision')).toHaveLength(2);
  });

  it('under an answer, lists only what was found that the answer does not cite', async () => {
    const user = userEvent.setup();
    open();
    await askFirst(user);
    await act(async () => server.stream().found(HITS));
    await screen.findByTestId('found');
    await answerWith(ANSWER);
    const found = screen.getByTestId('found');
    expect(found).toHaveAccessibleName('Хайлтаар олдсон бусад заалтууд');
    const rows = within(found).getAllByTestId('found-provision');
    expect(rows).toHaveLength(1);
    expect(rows[0]).toHaveTextContent('Замын хөдөлгөөний дүрэм · 3.5');

    // When the answer cites all of it, there is nothing else to list.
    await user.type(screen.getByLabelText('Асуулт'), 'Дахиад нэг асуулт');
    await user.click(button('Илгээх'));
    await act(async () => server.stream().found([HITS[0]]));
    await waitFor(() => expect(screen.getAllByTestId('found')).toHaveLength(2));
    await act(async () => server.stream().answer(ANSWER));
    await waitFor(() => expect(screen.getAllByTestId('answer')).toHaveLength(2));
    expect(screen.getAllByTestId('found')).toHaveLength(1);
  });

  it('lays out the figures as the backend gave them, each with where it comes from', async () => {
    const user = userEvent.setup();
    open();
    await askFirst(user);
    const card = await answerWith(ANSWER);
    expect(within(card).queryByTestId('reviewed')).toBeNull();

    const steps = within(card).getAllByRole('listitem').filter(li => li.closest('ol'));
    expect(steps.map(li => li.textContent)).toEqual(['1Шийтгэлийн хуудсаа авч, огноог нь шалгана.', '2Торгуулиа хугацаанд нь төлнө.']);

    expect(within(card).getByRole('heading', { name: 'Хуульд заасан шийтгэл' })).toBeInTheDocument();
    const penalty = within(card).getByTestId('penalty');
    expect(penalty).toHaveTextContent('400,000 ₮');
    expect(penalty).toHaveTextContent('400 нэгж');
    expect(penalty).toHaveTextContent('12 сар (1 жил)');
    expect(penalty).not.toHaveTextContent('баривчлах');
    expect(card).toHaveTextContent('Хамаарах этгээд: Хувь хүн.');
    expect(card).toHaveTextContent('Эрх бүхий албан тушаалтан хянаж баталгаажуулсан заалтад үндэслэв.');
    expect(card).toHaveTextContent('Эцсийн хэмжээг эрх бүхий албан тушаалтан, эсхүл шүүх тогтооно.');

    const [appeal, pay] = within(card).getAllByTestId('deadline');
    expect(appeal).toHaveTextContent('Гомдол гаргах: ажлын 5 өдөр');
    expect(appeal).toHaveTextContent('Ажлын өдрөөр тоолно.');
    expect(appeal).toHaveTextContent('Тоолж эхлэх үе: Шийтгэлийн хуудсыг гардан авсан өдрөөс');
    expect(appeal).toHaveTextContent('Хэтрүүлбэл: Гомдол гаргах эрхээ алдана.');
    expect(appeal).toHaveTextContent('Үндэслэл: Зөрчил шалган шийдвэрлэх тухай хууль · 1.12');
    // No trigger: the card says so in words instead of leaving a bare number.
    expect(pay).toHaveTextContent('Торгууль төлөх: хуанлийн 15 хоног');
    expect(pay).toHaveTextContent('Хуанлийн хоногоор тоолно.');
    expect(pay).toHaveTextContent(CONFIRM_START);

    // Options are alternatives; the linked deadline and the provisions are named, once each.
    expect(card).toHaveTextContent('Дараалал нь зөвлөмж биш.');
    const option = within(card).getByText('Шийтгэлийг эс зөвшөөрвөл гомдол гаргана.').closest('li')!;
    expect(option).toHaveTextContent('Хугацаа:ажлын 5 өдөр');
    expect(option).toHaveTextContent('Үндэслэл:Зөрчил шалган шийдвэрлэх тухай хууль · 1.12');
    expect(option.textContent!.match(/1\.12/g)).toHaveLength(1);
    // A provision the answer cites by part is named with it, as in the sources below.
    const pay2 = within(card).getByText('Шийтгэлийг хүлээн зөвшөөрч төлнө.').closest('li')!;
    expect(pay2).toHaveTextContent('Үндэслэл:Зөрчлийн тухай хууль · 14.7.9');

    const [first, second] = within(card).getAllByTestId('citation');
    expect(first).toHaveTextContent('Зөрчлийн тухай хууль · 14.7.9');
    expect(first).toHaveTextContent('Хуулийн бичвэрээс' + ANSWER.citations![0].quote);
    expect(first).toHaveTextContent('Туслахын тайлбар' + ANSWER.citations![0].whyRelevant);
    const link = within(first).getByRole('link', { hidden: true });
    expect(link).toHaveAttribute('href', 'https://legalinfo.mn/mn/detail?lawId=zorchil');
    expect(link).toHaveAttribute('target', '_blank');
    expect(link).toHaveAttribute('rel', 'noopener noreferrer');
    // No quote from the backend, no quote on the page; and a javascript: address is not a link.
    expect(second).toHaveTextContent('Зөрчил шалган шийдвэрлэх тухай хууль · 1.12');
    expect(second).not.toHaveTextContent('Хуулийн бичвэрээс');
    expect(within(second).queryByRole('link', { hidden: true })).toBeNull();

    expect(card).toHaveTextContent('Хаана хандах вэ' + ANSWER.escalation);
    expect(within(card).getByTestId('disclaimer')).toHaveTextContent(DISCLAIMER);
    expect(screen.getByText('Хуулийн бичвэр: 2026.12.22')).toBeInTheDocument();
  });

  it('says so when an amount was not reviewed, when the basis is thin, and shows detention as the alternative', async () => {
    const user = userEvent.setup();
    open();
    await askFirst(user);
    const card = await answerWith({
      ...ANSWER,
      confidence: 'LOW',
      penalty: {
        unitsMin: 100, unitsMax: 250, mntMin: null, mntMax: null, licenceDeprived: false,
        licenceMonthsMin: null, licenceMonthsMax: null, detentionDaysMin: 7, detentionDaysMax: 30,
        subject: 'unknown', verified: false,
      },
      disclaimer: null,
    });
    expect(card).toHaveTextContent('Энэ хариултын үндэслэл хангалтгүй байж болзошгүй.');
    expect(within(card).getByRole('heading', { name: 'Тооцоолсон шийтгэлийн хэмжээ' })).toBeInTheDocument();
    const penalty = within(card).getByTestId('penalty');
    expect(penalty).toHaveTextContent('Торгууль100–250 нэгж');
    expect(penalty).toHaveTextContent('Эсхүл баривчлах7–30 хоног');
    expect(penalty).not.toHaveTextContent('Жолоодох эрх');
    expect(card).toHaveTextContent('Хуулийн бичвэрээс автоматаар уншсан тооцоолол бөгөөд албан ёсоор хянагдаагүй.');
    expect(card).not.toHaveTextContent('Хамаарах этгээд');
    // Never an answer without a disclaimer under it.
    expect(within(card).getByTestId('disclaimer')).toHaveTextContent('хууль зүйн зөвлөгөө биш');
  });

  it('shows a refusal as a refusal: no amounts, no deadlines, where to turn', async () => {
    const user = userEvent.setup();
    open();
    await askFirst(user, 'Маргааш бороо орох уу?');
    const card = await answerWith({ ...REFUSAL, penalty: ANSWER.penalty, deadlines: ANSWER.deadlines });
    expect(card).toHaveTextContent(REFUSAL.situationSummary!);
    expect(card).toHaveTextContent(REFUSAL.escalation!);
    expect(within(card).queryByTestId('penalty')).toBeNull();
    expect(within(card).queryByTestId('deadline')).toBeNull();
    expect(within(card).queryByTestId('citation')).toBeNull();
    expect(within(card).getByTestId('disclaimer')).toHaveTextContent(DISCLAIMER);

    // The thread is still there after a look at the help page.
    await user.click(within(card).getByRole('link', { name: 'Тусламж, яаралтай дугаар' }));
    expect(screen.getByRole('heading', { name: 'Тусламж' })).toBeInTheDocument();
    await user.click(screen.getAllByRole('link', { name: 'Асуух' })[0]);
    expect(screen.getByText('Маргааш бороо орох уу?')).toBeInTheDocument();
    expect(screen.getByTestId('answer')).toHaveTextContent(REFUSAL.situationSummary!);
  });

  it('labels an answer staff wrote and a second reviewer approved, with the question it was written for', async () => {
    const user = userEvent.setup();
    open();
    await askFirst(user, 'b angilal ymar mashin unaj boloh ve');
    const card = await answerWith({
      ...ANSWER, immediateSteps: [], options: [], penalty: null, deadlines: [], escalation: null,
      situationSummary: 'Б ангиллаар суудлын автомашин жолоодно.',
      reviewed: { faqId: 4, question: 'Б ангиллын үнэмлэхээр ямар машин жолоодох вэ?',
                  approvedAt: '2026-12-24T09:00:00.000+08:00' },
    });
    const note = within(card).getByTestId('reviewed');
    expect(note).toHaveTextContent('Хянагдсан хариулт · 2026-12-24');
    // The question it answers, so the reader can tell whether it is theirs.
    expect(note).toHaveTextContent('«Б ангиллын үнэмлэхээр ямар машин жолоодох вэ?»');
    expect(note).toHaveTextContent('Таны асуулт үүнээс өөр бол');
    expect(card).toHaveTextContent('Б ангиллаар суудлын автомашин жолоодно.');
    expect(within(card).getAllByTestId('citation').length).toBeGreaterThan(0);
  });

  it('treats an answer with no provision behind it as a refusal, whatever it claims', async () => {
    const user = userEvent.setup();
    open();
    await askFirst(user);
    const card = await answerWith({ ...ANSWER, citations: [], grounded: true });
    expect(within(card).queryByTestId('penalty')).toBeNull();
    expect(within(card).queryByTestId('deadline')).toBeNull();
    expect(card).not.toHaveTextContent('400,000');
  });

  it('shows text from the backend as text, and reads the laws once the backend is up', async () => {
    server.state.laws = null;
    const user = userEvent.setup();
    open();
    await askFirst(user);
    server.state.laws = LAWS;
    const card = await answerWith({
      ...ANSWER,
      situationSummary: '<img src=x onerror=alert(1)> <b>тод</b>',
      citations: [
        ANSWER.citations![0],
        { chunkId: 'shine:9.9', lawId: 'shine', article: '9.9', part: null, quote: null, whyRelevant: '<script>alert(1)</script>' },
      ],
    });
    expect(card).toHaveTextContent('<img src=x onerror=alert(1)> <b>тод</b>');
    expect(card.querySelector('img, b, script')).toBeNull();
    // A law the list does not know still has a label.
    expect(within(card).getAllByTestId('citation')[1]).toHaveTextContent('Хуулийн заалт · 9.9');
    // The list was unreadable at first; the answer proves the backend is there now.
    await waitFor(() => expect(within(card).getAllByTestId('citation')[0]).toHaveTextContent('Зөрчлийн тухай хууль · 14.7.9'));
  });

  it('reads an answer whose bytes arrive split in the middle of a letter', async () => {
    const user = userEvent.setup();
    open();
    await askFirst(user);
    const bytes = new TextEncoder().encode(`event:answer\ndata:${JSON.stringify(ANSWER)}\n\n`);
    const cut = bytes.findIndex(b => b >= 0xd0) + 1; // between the two bytes of a Cyrillic letter
    await act(async () => server.stream().bytes(bytes.slice(0, cut)));
    expect(screen.queryByTestId('answer')).toBeNull();
    await act(async () => server.stream().bytes(bytes.slice(cut)));
    expect(await screen.findByTestId('answer')).toHaveTextContent(ANSWER.situationSummary!);
  });
});

describe('the field', () => {
  it('asks an example as written', async () => {
    const user = userEvent.setup();
    open();
    await user.click(button('Улаан гэрлээр гарсан бол ямар торгуультай вэ?'));
    expect(server.questions()[0].body).toEqual({ text: 'Улаан гэрлээр гарсан бол ямар торгуультай вэ?' });
  });

  it('sends on Enter, breaks the line on Shift+Enter, and sends nothing empty', async () => {
    const user = userEvent.setup();
    open();
    const field = screen.getByLabelText('Нөхцөл байдлаа бичих');
    expect(button('Асуух')).toBeDisabled();
    await user.type(field, '   {Enter}');
    expect(server.questions()).toHaveLength(0);
    await user.clear(field);
    await user.type(field, 'Осол гарлаа{Shift>}{Enter}{/Shift}яах вэ?');
    expect(server.questions()).toHaveLength(0);
    await user.type(field, '{Enter}');
    expect(server.questions()[0].body).toEqual({ text: 'Осол гарлаа\nяах вэ?' });
  });

  it('counts down to the limit and does not send past it', async () => {
    open();
    const field = screen.getByLabelText('Нөхцөл байдлаа бичих');
    fireEvent.change(field, { target: { value: 'а'.repeat(1900) } });
    expect(screen.getByText('1900 / 2000')).toBeInTheDocument();
    expect(screen.queryByRole('alert')).toBeNull();
    fireEvent.change(field, { target: { value: 'а'.repeat(2001) } });
    expect(screen.getByText('2001 / 2000')).toBeInTheDocument();
    expect(screen.getByRole('alert')).toHaveTextContent('Асуулт хэт урт байна.');
    expect(button('Асуух')).toBeDisabled();
    fireEvent.keyDown(field, { key: 'Enter' });
    expect(server.questions()).toHaveLength(0);
    expect(field).toHaveValue('а'.repeat(2001));
  });

  it('answers one question at a time; waiting can be stopped and the question asked again', async () => {
    const user = userEvent.setup();
    open();
    await askFirst(user);
    const next = screen.getByLabelText('Асуулт');
    expect(next).toHaveAttribute('placeholder', 'Хариулт бэлтгэж байна…');
    await user.type(next, 'Хоёр дахь асуулт{Enter}');
    expect(button('Илгээх')).toBeDisabled();
    expect(server.questions()).toHaveLength(1);
    expect(next).toHaveValue('Хоёр дахь асуулт');

    await user.click(button('Зогсоох'));
    await waitFor(() => expect(screen.getByRole('status')).toHaveTextContent('Хариулт хүлээхийг зогсоолоо.'));
    expect(server.stream().state.aborted).toBe(true);
    expect(screen.queryByTestId('answer')).toBeNull();

    await user.click(button('Дахин асуух'));
    expect(server.questions()).toHaveLength(2);
    expect(server.questions()[1].body).toEqual({ text: QUESTION });
    await answerWith(ANSWER);
    // The text typed meanwhile was kept, and can be sent now.
    await user.click(button('Илгээх'));
    expect(server.questions()[2].body).toEqual({ text: 'Хоёр дахь асуулт' });
    expect(next).toHaveValue('');
    expect(screen.getAllByTestId('turn')).toHaveLength(2);
  });

  it('starts over with a clean page, ending the request in progress', async () => {
    const user = userEvent.setup();
    open();
    expect(screen.queryByRole('button', { name: 'Шинэ асуулт' })).toBeNull();
    await askFirst(user);
    await user.click(button('Шинэ асуулт'));
    expect(server.stream().state.aborted).toBe(true);
    expect(screen.getByRole('heading', { name: 'Ямар нөхцөлд орсон бэ?' })).toBeInTheDocument();
    expect(screen.queryByTestId('turn')).toBeNull();
    // The page is free for the next question at once.
    await askFirst(user, 'Шинэ асуулт байна');
    expect(server.questions()).toHaveLength(2);
    await answerWith(ANSWER);
    expect(screen.getAllByTestId('turn')).toHaveLength(1);
  });
});

describe('a reviewed answer offered', () => {
  const OFFERED = REVIEWED.reviewed!.question!;

  /** Asks, and the backend offers the reviewed answer's question first. */
  async function askOffered(user: User) {
    await askFirst(user);
    await act(async () => server.stream().offer({ faqId: 12, question: OFFERED }));
    return screen.findByTestId('offer');
  }

  it('offers the question; taking it stops the answer being written and shows the reviewed one', async () => {
    const user = userEvent.setup();
    open();
    const offer = await askOffered(user);
    expect(offer).toHaveTextContent('Хянагдсан хариулттай асуулт');
    expect(offer).toHaveTextContent('Таны асуулт үүнтэй ижил бол дарна уу:');
    expect(offer).toHaveTextContent('Хянагдсан хариулт шууд гарч, бичиж буй хариулт зогсоно.');
    // Not taken, the model's answer is written meanwhile.
    await act(async () => server.stream().draft({ situationSummary: 'Согтуугаар жолоодсон', immediateSteps: [], options: [] }));
    expect(await screen.findByTestId('draft')).toBeInTheDocument();

    await user.click(within(offer).getByRole('button', { name: OFFERED }));
    expect(server.stream().state.aborted).toBe(true);
    // What was asked goes with it: the log records it as taken for that question.
    expect(server.taken()).toHaveLength(1);
    expect(server.taken()[0].body).toEqual({ text: QUESTION, faqId: 12 });
    const card = await screen.findByTestId('answer');
    expect(within(card).getByTestId('reviewed')).toHaveTextContent('Хянагдсан хариулт');
    expect(card).toHaveTextContent(REVIEWED.situationSummary!);

    const turns = screen.getAllByTestId('turn');
    expect(turns).toHaveLength(2);
    expect(turns[0]).toHaveTextContent('Хянагдсан хариултыг сонгосон тул энэ хариултыг зогсоолоо.');
    expect(turns[1]).toHaveTextContent(OFFERED);
    expect(screen.queryByTestId('offer')).toBeNull();
    expect(server.questions()).toHaveLength(1);
  });

  it('keeps the offer under the model\'s answer, and not while another question is answered', async () => {
    const user = userEvent.setup();
    open();
    await askOffered(user);
    await answerWith(ANSWER);
    const offer = screen.getByTestId('offer');
    expect(offer).toHaveTextContent('Хянагдсан хариулт доор гарна.');

    await user.type(screen.getByLabelText('Асуулт'), 'Хоёр дахь асуулт{Enter}');
    expect(within(offer).getByRole('button', { name: OFFERED })).toBeDisabled();
    await act(async () => server.stream().answer(ANSWER));
    await waitFor(() => expect(screen.getAllByTestId('answer')).toHaveLength(2));

    await user.click(within(offer).getByRole('button', { name: OFFERED }));
    await waitFor(() => expect(screen.getAllByTestId('answer')).toHaveLength(3));
    expect(server.taken()[0].body).toEqual({ text: QUESTION, faqId: 12 });
    // The answer it was offered with stays as it was.
    expect(screen.getAllByTestId('answer')[0]).toHaveTextContent(ANSWER.situationSummary!);
  });

  it('says so when the answer taken is not given now, and tries again only where that can help', async () => {
    const user = userEvent.setup();
    open();
    server.state.takeRefusals.push({ status: 503, body: { message: MESSAGES.unavailable } },
      { status: 404, body: { message: MESSAGES.gone } });
    await askOffered(user);
    await answerWith(ANSWER);
    await user.click(within(screen.getByTestId('offer')).getByRole('button', { name: OFFERED }));
    await expectAlert(MESSAGES.unavailable);

    // Taken again, not asked again.
    await user.click(button('Дахин оролдох'));
    await expectAlert(MESSAGES.gone);
    expect(server.taken()).toHaveLength(2);
    expect(server.taken()[1].body).toEqual({ text: QUESTION, faqId: 12 });
    expect(server.questions()).toHaveLength(1);
    expect(screen.queryByRole('button', { name: 'Дахин оролдох' })).toBeNull();
  });
});

describe('no answer', () => {
  it('says why in words meant for the reader, and offers to try again where that can help', async () => {
    server.state.refusals = [
      { status: 429, body: { message: 'Хэт олон асуулт ирлээ. Түр хүлээнэ үү.' }, headers: { 'Retry-After': '60' } },
      { status: 503, body: { message: 'Хариулах загвар одоогоор ажиллахгүй байна.' } },
      { status: 502, body: '<html>Bad Gateway</html>' },
      'network',
      { status: 500, body: { error: 'Internal Server Error' } },
    ];
    const user = userEvent.setup();
    open();
    await askFirst(user);
    await expectAlert('Хэт олон асуулт ирлээ. Түр хүлээнэ үү.');
    await user.click(button('Дахин оролдох'));
    await expectAlert('Хариулах загвар одоогоор ажиллахгүй байна.');
    await user.click(button('Дахин оролдох'));
    await expectAlert(MESSAGES.unavailable);
    await user.click(button('Дахин оролдох'));
    await expectAlert(MESSAGES.network);
    await user.click(button('Дахин оролдох'));
    await expectAlert(MESSAGES.failed);

    // The same question each time, and it can still be answered.
    await user.click(button('Дахин оролдох'));
    expect(server.questions()).toHaveLength(6);
    expect(new Set(server.questions().map(c => c.body!.text))).toEqual(new Set([QUESTION]));
    await answerWith(ANSWER);
    expect(screen.queryByRole('alert')).toBeNull();
    expect(screen.getAllByTestId('turn')).toHaveLength(1);
  });

  it('does not offer to resend a question the server will refuse again', async () => {
    server.state.refusals = [{ status: 400, body: { message: 'text must be 1-2000 characters' } }];
    const user = userEvent.setup();
    open();
    await askFirst(user);
    await expectAlert(MESSAGES.rejected);
    expect(screen.getByRole('alert')).not.toHaveTextContent('text must be');
    expect(screen.queryByRole('button', { name: 'Дахин оролдох' })).toBeNull();
  });

  it('handles a stream that fails after it has started', async () => {
    const user = userEvent.setup();
    open();
    await askFirst(user);

    // The model server went away: the backend says so in an event.
    await act(async () => server.stream().progress('Хууль тогтоомжоос хайж байна'));
    await act(async () => server.stream().error('Хариулах загвар одоогоор ажиллахгүй байна.'));
    await expectAlert('Хариулах загвар одоогоор ажиллахгүй байна.');
    expect(screen.queryByText('Хууль тогтоомжоос хайж байна')).toBeNull();

    // The stream closed with no answer.
    await user.click(button('Дахин оролдох'));
    await act(async () => server.stream().end());
    await expectAlert(MESSAGES.failed);

    // The connection was lost on the way.
    await user.click(button('Дахин оролдох'));
    await act(async () => server.stream().drop());
    await expectAlert(MESSAGES.network);

    // The answer is not JSON.
    await user.click(button('Дахин оролдох'));
    await act(async () => server.stream().raw('event:answer\ndata:{"situationSummary":\n\n'));
    await expectAlert(MESSAGES.failed);
    expect(screen.queryByTestId('answer')).toBeNull();
  });
});

describe('the help page', () => {
  it('has the emergency numbers as phone links and the laws with the day of their text', async () => {
    open('/help');
    expect(screen.getByRole('link', { name: /102/ })).toHaveAttribute('href', 'tel:102');
    expect(screen.getByRole('link', { name: /103/ })).toHaveAttribute('href', 'tel:103');
    expect(screen.getByRole('link', { name: /105/ })).toHaveAttribute('href', 'tel:105');

    const rows = within(await screen.findByTestId('laws')).getAllByRole('listitem');
    expect(rows.map(li => li.textContent)).toEqual([
      'Замын хөдөлгөөний дүрэм2026.12.20',
      'Зөрчил шалган шийдвэрлэх тухай хууль2026.12.21',
      'Зөрчлийн тухай хууль2026.12.22',
    ]);
    expect(within(rows[0]).getByRole('link')).toHaveAttribute('href', 'https://legalinfo.mn/mn/detail?lawId=durem');
    expect(within(rows[0]).getByRole('link')).toHaveAttribute('rel', 'noopener noreferrer');
    expect(within(rows[1]).queryByRole('link')).toBeNull(); // javascript:
  });

  it('says so when the laws could not be read, and reads them again on request', async () => {
    server.state.laws = null;
    const user = userEvent.setup();
    open('/help');
    expect(await screen.findByRole('alert')).toHaveTextContent('Жагсаалтыг уншиж чадсангүй.');
    server.state.laws = LAWS;
    await user.click(button('Дахин оролдох'));
    expect(within(await screen.findByTestId('laws')).getAllByRole('listitem')).toHaveLength(3);
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('sends an unknown address to the first page', () => {
    open('/admin');
    expect(screen.getByRole('heading', { name: 'Ямар нөхцөлд орсон бэ?' })).toBeInTheDocument();
  });
});

describe('the theme', () => {
  it('switches between day and night and remembers only that', async () => {
    const user = userEvent.setup();
    open();
    await user.click(button('Шөнийн горим'));
    expect(document.documentElement).toHaveClass('dark');
    expect(localStorage.getItem('theme')).toBe('dark');
    await user.click(button('Өдрийн горим'));
    expect(document.documentElement).not.toHaveClass('dark');

    // A question and its answer leave nothing in the browser.
    await askFirst(user);
    await answerWith(ANSWER);
    expect(Object.keys(localStorage)).toEqual(['theme']);
    expect(sessionStorage.length).toBe(0);
    expect(document.cookie).toBe('');
  });
});
