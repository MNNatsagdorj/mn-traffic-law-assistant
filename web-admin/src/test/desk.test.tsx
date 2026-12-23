// The admin site against a fake backend (fakeServer.ts): sign-in, the review
// desk and the history list. Ported from the old review.html simulation
// (backend/src/test/js/review_desk_sim.js), scenario by scenario, plus the
// sign-in flow that replaced the browser's Basic dialog.
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../App';
import { CODE, fakeServer, SECRET, START_AGAIN, WRONG_CODE } from './fakeServer';

let server: ReturnType<typeof fakeServer>;

beforeEach(() => {
  server = fakeServer();
  vi.stubGlobal('fetch', server.fetch);
});
afterEach(() => vi.unstubAllGlobals());

function open(path = '/review') {
  return render(<MemoryRouter initialEntries={[path]}><AppRoutes /></MemoryRouter>);
}

/** The password step only. */
async function password(user: ReturnType<typeof userEvent.setup>, pw = 'pw') {
  await user.type(await screen.findByLabelText('Нэвтрэх нэр'), 'bat');
  await user.type(screen.getByLabelText('Нууц үг'), pw);
  await user.click(screen.getByRole('button', { name: 'Үргэлжлүүлэх' }));
}

/** The code step. */
async function code(user: ReturnType<typeof userEvent.setup>, value = CODE) {
  await user.type(await screen.findByLabelText('6 оронтой код'), value);
  await user.click(screen.getByRole('button', { name: 'Нэвтрэх' }));
}

async function signIn(user: ReturnType<typeof userEvent.setup>, pw = 'pw') {
  await password(user, pw);
  if (pw === 'pw') await code(user);
}

const count = () => screen.getByTestId('count').textContent;
const button = (name: RegExp | string) => screen.getByRole('button', { name });
const alertText = () => screen.queryByRole('alert')?.textContent ?? null;
const lastBody = () => server.posts().at(-1)!.body!;
const provisionItems = () =>
  within(screen.getByRole('region', { name: 'Энэ заалтын түүх' })).getAllByRole('listitem');

describe('sign-in', () => {
  it('asks for an account first, refuses a wrong password with the server message, then opens the desk', async () => {
    const user = userEvent.setup();
    open('/review');
    expect(await screen.findByRole('form', { name: 'Нэвтрэх' })).toBeInTheDocument();
    expect(server.gets('/api/review/').length).toBe(0);

    await signIn(user, 'wrong');
    expect(await screen.findByRole('alert')).toHaveTextContent('Нэвтрэх нэр эсвэл нууц үг буруу байна.');
    expect(screen.getByLabelText('Нууц үг')).toHaveValue('');

    await user.clear(screen.getByLabelText('Нэвтрэх нэр'));
    await signIn(user);
    expect(await screen.findByTestId('who')).toHaveTextContent('Бат (bat)');
    expect(screen.getByTestId('stage')).toHaveTextContent('Хууль зүйн баталгаа');
    // the login carried the anonymous token; after it the site re-read /me,
    // and the code went with the token of the session the password made
    const login = server.posts().find(c => c.path === '/api/auth/login')!;
    expect(login.headers['X-CSRF-TOKEN']).toBe('tok-anon');
    const second = server.posts().find(c => c.path === '/api/auth/second-factor')!;
    expect(second.headers['X-CSRF-TOKEN']).toBe('tok-pw');
    expect(second.body).toEqual({ code: CODE });
    await waitFor(() => expect(count()).toBe('1 / 3'));
    expect(screen.getByTestId('counts')).toHaveTextContent('Хүлээгдэж буй 10');
  });

  it('asks for the code after the password and signs in only with the right one', async () => {
    const user = userEvent.setup();
    open('/review');
    await password(user);
    expect(await screen.findByRole('form', { name: 'Баталгаажуулах код' })).toBeInTheDocument();
    expect(screen.queryByTestId('qr')).toBeNull();
    expect(server.gets('/api/review/').length).toBe(0);

    await code(user, '000000');
    expect(await screen.findByRole('alert')).toHaveTextContent(WRONG_CODE);
    expect(screen.getByLabelText('6 оронтой код')).toHaveValue('');
    expect(screen.queryByTestId('who')).toBeNull();

    // letters are not typed into the field; a space between the halves is fine
    await code(user, '12a3 456');
    expect(await screen.findByTestId('who')).toHaveTextContent('Бат (bat)');
    expect(server.posts().at(-1)!.body).toEqual({ code: '123 456' });
  });

  it('sets the authenticator app up at the first sign-in, from a QR code or the key as text', async () => {
    server = fakeServer({ username: 'bat', displayName: 'Бат', role: 'official', password: 'pw', enrolled: false });
    vi.stubGlobal('fetch', server.fetch);
    const user = userEvent.setup();
    open('/review');
    await password(user);
    expect(await screen.findByRole('heading', { name: 'Хоёр дахь алхмыг тохируулах' })).toBeInTheDocument();
    const qr = screen.getByRole('img', { name: 'Баталгаажуулах аппад уншуулах QR код' });
    expect(qr.querySelector('path')!.getAttribute('d')).toMatch(/^M\d+ \d+h1v1h-1z/);
    expect(screen.getByTestId('secret')).toHaveTextContent(SECRET.replace(/(.{4})(?=.)/g, '$1 '));
    await code(user);
    expect(await screen.findByTestId('who')).toHaveTextContent('Бат (bat)');
    expect(server.enrolled).toBe(true);
  });

  it('goes back to the password when the code came too late', async () => {
    const user = userEvent.setup();
    open('/review');
    await password(user);
    await screen.findByRole('form', { name: 'Баталгаажуулах код' });
    server.pending = false;   // five minutes went by
    await code(user);
    expect(await screen.findByRole('form', { name: 'Нэвтрэх' })).toBeInTheDocument();
    expect(screen.getByRole('alert')).toHaveTextContent(START_AGAIN);

    // the name is kept; "Буцах" goes back by hand
    expect(screen.getByLabelText('Нэвтрэх нэр')).toHaveValue('bat');
    await user.clear(screen.getByLabelText('Нэвтрэх нэр'));
    await password(user);
    await user.click(await screen.findByRole('button', { name: 'Буцах' }));
    expect(screen.getByRole('form', { name: 'Нэвтрэх' })).toBeInTheDocument();
  });

  it('signs out to the sign-in screen', async () => {
    const user = userEvent.setup();
    server.signedIn = true;
    server.csrf = 'tok-1';
    open();
    await waitFor(() => expect(count()).toBe('1 / 3'));
    await user.click(button('Гарах'));
    expect(await screen.findByRole('form', { name: 'Нэвтрэх' })).toBeInTheDocument();
    expect(server.posts().at(-1)!.path).toBe('/api/auth/logout');
    expect(server.signedIn).toBe(false);
  });

  it('goes back to sign-in, saying why, when the session ends', async () => {
    server.signedIn = true;
    server.csrf = 'tok-1';
    open();
    await waitFor(() => expect(count()).toBe('1 / 3'));
    server.expire();
    fireEvent.click(button(/Баталгаажуулах/));
    expect(await screen.findByRole('alert')).toHaveTextContent('Нэвтрэлтийн хугацаа дууссан');
    expect(screen.getByRole('form', { name: 'Нэвтрэх' })).toBeInTheDocument();
    // stale token: refused, token re-read, retried once, then 401
    expect(server.posts().map(c => c.headers['X-CSRF-TOKEN'])).toEqual(['tok-1', 'tok-expired']);
  });
});

describe('the desk', () => {
  beforeEach(() => {
    server.signedIn = true;
    server.csrf = 'tok-1';
  });

  it('works through the queue the way the old desk did', async () => {
    const user = userEvent.setup();
    server.holdRow = 1;   // row 1's history answers late
    const { container } = open();
    await waitFor(() => expect(count()).toBe('1 / 3'));
    expect(screen.getByText(/14\.7 дугаар зүйлийн 5\.3 дахь хэсэг/)).toBeInTheDocument();
    expect(container.querySelector('mark')!.textContent).toBe('дөрвөн зуун\nнэгжтэй');
    expect(screen.getByRole('link', { name: /14\.7/ })).toHaveAttribute('href', 'https://legalinfo.mn/x');

    // 1. a failed decision stays on the row and says why
    server.replies.push({ status: 409, body: { message: 'STALE-MSG' } });
    await user.click(button(/Баталгаажуулах/));
    await waitFor(() => expect(alertText()).toBe('STALE-MSG'));
    expect(count()).toBe('1 / 3');
    server.replies.push('network');
    await user.click(button(/Баталгаажуулах/));
    await waitFor(() => expect(alertText()).toMatch(/Сервертэй холбогдож/));
    expect(count()).toBe('1 / 3');

    // 2. a double press sends one request; the account, not the page, says who
    const before = server.posts().length;
    act(() => {
      fireEvent.keyDown(document.body, { key: '1' });
      fireEvent.keyDown(document.body, { key: '1' });
    });
    await waitFor(() => expect(count()).toBe('2 / 3'));
    expect(server.posts().length - before).toBe(1);
    expect(alertText()).toBeNull();
    expect(lastBody()).toEqual({ kind: 'penalty', rowId: 1, action: 'approve', reason: null });
    expect(server.posts().at(-1)!.headers['X-CSRF-TOKEN']).toBe('tok-1');

    // 2b. the provision's history under the claim; row 1's late answer is dropped
    expect(server.gets('/api/review/history/provision?kind=penalty&rowId=1').length).toBeGreaterThan(0);
    expect(server.gets('/api/review/history/provision?kind=deadline&rowId=2').length).toBeGreaterThan(0);
    await screen.findByRole('region', { name: 'Энэ заалтын түүх' });
    await act(async () => server.release!());
    expect(screen.queryByText(/STALE/)).toBeNull();
    const li = provisionItems();
    expect(li).toHaveLength(4);   // the carried-over removal of a reload is not listed
    expect(li[0]).toHaveTextContent(/Уншилт зөв гэж шалгасан · Хөгжүүлэгч/);
    expect(li[0]).toHaveTextContent(/2026-12-22 \d\d:\d\d/);
    expect(li[0]).not.toHaveTextContent('5 day');   // the row on screen is not repeated
    expect(li[1]).toHaveAttribute('data-warn');
    expect(li[1]).toHaveTextContent(/Дахин ачаалахад шийдвэр алдагдсан · дахин ачаалалт/);
    expect(li[1]).toHaveTextContent('7 day · appeal');
    expect(li[2]).toHaveTextContent('Татгалзсан');
    expect(li[2]).toHaveTextContent('“<b>буруу</b>”');   // shown as text
    expect(li[2]).toHaveTextContent('Тухайн үеийн хуулийн бичвэр одоогийнхоос өөр байсан');
    expect(li[2]).toHaveTextContent('Бат<script>');
    expect(li[3]).toHaveAttribute('data-warn');
    expect(li[3]).toHaveTextContent('postgres — өгөгдлийн сангаас шууд');
    expect(container.querySelector('li b, li script')).toBeNull();

    // 3. markup and javascript: URLs from the data are inert
    expect(container.querySelector('img')).toBeNull();
    expect(screen.getByTestId('article')).toHaveTextContent('<img src=x onerror=alert(1)> ажлын 5 өдөр');
    expect(container.querySelector('a[href^="javascript"]')).toBeNull();

    // 4. cancelling the reject dialog rejects nothing; typing in it decides nothing
    const n = server.posts().length;
    await user.keyboard('2');
    const dialog = await screen.findByRole('dialog');
    await user.type(within(dialog).getByLabelText('Татгалзах шалтгаан'), '1 0');
    await user.click(within(dialog).getByRole('button', { name: 'Болих' }));
    expect(screen.queryByRole('dialog')).toBeNull();
    await user.keyboard('2');
    await user.keyboard('{Escape}');
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(server.posts().length).toBe(n);
    expect(count()).toBe('2 / 3');

    // 5. undo after a skip goes back to the undone row, and sends the action
    await user.keyboard('3');
    expect(screen.getByText(/Замын хөдөлгөөний дүрмийн 12\.2/)).toBeInTheDocument();
    await user.keyboard('0');
    await waitFor(() => expect(count()).toBe('1 / 3'));
    expect(server.posts().at(-1)!.path).toBe('/api/review/undo');
    expect(lastBody()).toEqual({ kind: 'penalty', rowId: 1, action: 'approve' });
    expect(screen.getByText(/14\.7 дугаар зүйл/, { selector: 'div' })).toBeInTheDocument();
    expect(button(/Буцаах/)).toBeDisabled();

    // 6. an expired CSRF token is refreshed once and the decision retried
    server.csrf = 'tok-2';
    await user.click(button(/Баталгаажуулах/));
    await waitFor(() => expect(count()).toBe('2 / 3'));
    expect(server.posts().slice(-2).map(c => c.headers['X-CSRF-TOKEN'])).toEqual(['tok-1', 'tok-2']);

    // 7. a role refusal (403 with our message) is shown, not retried
    server.replies.push({ status: 403, body: { message: 'FORBIDDEN-MSG' } });
    const m = server.posts().length;
    await user.click(button(/Баталгаажуулах/));
    await waitFor(() => expect(alertText()).toBe('FORBIDDEN-MSG'));
    expect(server.posts().length - m).toBe(1);

    // 8. a reject with a reason; the end of the batch loads the next; all skipped -> says so
    await user.keyboard('3');                          // skip row 2 (still open)
    await user.keyboard('2');
    await user.type(within(await screen.findByRole('dialog')).getByLabelText('Татгалзах шалтгаан'), '  хуучин  ');
    await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Татгалзах' }));
    expect(await screen.findByText('Хянах мөр үлдсэнгүй (1 мөр алгассан).')).toBeInTheDocument();
    expect(lastBody()).toEqual({ kind: 'penalty', rowId: 3, action: 'reject', reason: 'хуучин' });
  });

  it('keeps the history list free of decisions, pages it back, and filters it', async () => {
    const user = userEvent.setup();
    const { container } = open();
    await waitFor(() => expect(count()).toBe('1 / 3'));
    await user.keyboard('3');                          // skip row 1
    expect(count()).toBe('2 / 3');

    await user.click(screen.getByRole('link', { name: 'Түүх' }));
    const list = await screen.findByRole('region', { name: 'Шийдвэрийн түүх' });
    expect(screen.queryByRole('button', { name: /Баталгаажуулах/ })).toBeNull();
    await waitFor(() => expect(within(list).getAllByRole('listitem')).toHaveLength(50));
    expect(server.gets('/api/review/history?').at(-1)!.path).toBe('/api/review/history?limit=50');
    expect(within(list).getAllByRole('listitem')[0])
      .toHaveTextContent('14.7 дугаар зүйлийн 5.3 дахь хэсэг · Зөрчлийн тухай — 400 нэгж · unknown');

    const posts = server.posts().length;
    await user.keyboard('120');
    expect(server.posts().length).toBe(posts);         // number keys decide nothing here

    await user.click(button('Цааш'));
    await waitFor(() => expect(within(list).getAllByRole('listitem')).toHaveLength(60));
    expect(server.gets('/api/review/history?').at(-1)!.path).toBe('/api/review/history?limit=50&before=111');
    expect(screen.queryByRole('button', { name: 'Цааш' })).toBeNull();

    await user.click(screen.getByLabelText('Зөвхөн миний'));
    await waitFor(() => expect(within(list).getAllByRole('listitem')).toHaveLength(20));
    expect(server.gets('/api/review/history?').at(-1)!.path).toMatch(/mine=true/);

    const queued = server.gets('/api/review/queue').length;
    await user.selectOptions(screen.getByLabelText('Төрөл'), 'deadline');
    await waitFor(() => expect(server.gets('/api/review/history?').at(-1)!.path).toMatch(/kind=deadline&mine=true/));
    expect(server.gets('/api/review/queue').length).toBe(queued);   // the queue waits for the desk

    await user.click(screen.getByRole('link', { name: 'Хянах' }));
    await waitFor(() => expect(server.gets('/api/review/queue').at(-1)!.path).toMatch(/kind=deadline/));
    await waitFor(() => expect(count()).toBe('1 / 1'));   // row 2; the skip was under the old filter
    expect(container.querySelector('mark')!.textContent).toBe('ажлын 5 өдөр');
  });

  it('labels the QA stage for a QA account', async () => {
    server = fakeServer({ username: 'dev1', displayName: 'Хөгжүүлэгч', role: 'qa', password: 'pw' });
    server.signedIn = true;
    server.csrf = 'tok-1';
    vi.stubGlobal('fetch', server.fetch);
    open();
    await waitFor(() => expect(count()).toBe('1 / 3'));
    expect(screen.getByTestId('stage')).toHaveTextContent('Хөгжүүлэгчийн шалгалт');
    expect(screen.getByTestId('counts')).toHaveTextContent('Хүлээгдэж буй 12');   // needsQa, not readyForOfficial
    fireEvent.click(button(/Уншилт зөв/));
    await waitFor(() => expect(count()).toBe('2 / 3'));
    expect(lastBody()).toMatchObject({ action: 'qa_pass', rowId: 1 });
  });
});
