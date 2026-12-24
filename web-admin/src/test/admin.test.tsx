// The super-admin's pages against the fake backend (fakeServer.ts): where
// each role lands, account management, the question log with its recorded
// reason, and one's own password.
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../App';
import { refusal } from '../admin/QuestionsPage';
import { CODE, fakeServer, QUESTIONS_TEXT } from './fakeServer';

const SUPERADMIN = { username: 'boldoo', displayName: 'Болдбаатар', role: 'superadmin', password: 'pw' };
const OFFICIAL = { username: 'bat', displayName: 'Бат', role: 'official', password: 'pw' };

let server: ReturnType<typeof fakeServer>;

function start(account = SUPERADMIN) {
  server = fakeServer({ ...account });
  vi.stubGlobal('fetch', server.fetch);
}
afterEach(() => vi.unstubAllGlobals());

function open(path: string) {
  return render(<MemoryRouter initialEntries={[path]}><AppRoutes /></MemoryRouter>);
}

async function signIn(user: ReturnType<typeof userEvent.setup>, username: string) {
  await user.type(await screen.findByLabelText('Нэвтрэх нэр'), username);
  await user.type(screen.getByLabelText('Нууц үг'), 'pw');
  await user.click(screen.getByRole('button', { name: 'Үргэлжлүүлэх' }));
  await user.type(await screen.findByLabelText('6 оронтой код'), CODE);
  await user.click(screen.getByRole('button', { name: 'Нэвтрэх' }));
}

const dialog = () => screen.getByRole('dialog');
const row = (username: string) => screen.getByRole('cell', { name: username }).closest('tr')!;

describe('where each role lands', () => {
  it('takes a super-admin to the accounts, never to the desk', async () => {
    start();
    const user = userEvent.setup();
    open('/review');
    await signIn(user, 'boldoo');
    expect(await screen.findByRole('cell', { name: 'dev1' })).toBeInTheDocument();
    expect(screen.getByTestId('stage')).toHaveTextContent('Супер админ');
    expect(screen.getByRole('link', { name: 'Асуултууд' })).toBeInTheDocument();
    expect(server.gets('/api/review/').length).toBe(0);
  });

  it('sends a reviewer who opens an admin page to the desk', async () => {
    start(OFFICIAL);
    const user = userEvent.setup();
    open('/admin/questions');
    await signIn(user, 'bat');
    expect(await screen.findByTestId('stage')).toHaveTextContent('Хууль зүйн баталгаа');
    await waitFor(() => expect(server.gets('/api/review/queue').length).toBe(1));
    expect(server.gets('/api/admin/').length).toBe(0);
  });
});

describe('accounts', () => {
  beforeEach(() => start());

  it('creates a desk account, checking the password length before sending', async () => {
    const user = userEvent.setup();
    open('/admin/accounts');
    await signIn(user, 'boldoo');
    await user.click(await screen.findByRole('button', { name: 'Шинэ бүртгэл' }));
    await user.type(screen.getByLabelText(/Нэвтрэх нэр/), ' Tuya ');
    await user.type(screen.getByLabelText('Харагдах нэр'), 'Туяа');
    await user.selectOptions(screen.getByLabelText('Эрх'), 'official');
    await user.type(screen.getByLabelText(/Анхны нууц үг/), 'short');
    await user.click(screen.getByRole('button', { name: 'Үүсгэх' }));
    expect(within(dialog()).getByRole('alert')).toHaveTextContent('дор хаяж 12');
    expect(server.posts().filter(c => c.path === '/api/admin/accounts')).toHaveLength(0);

    await user.type(screen.getByLabelText(/Анхны нууц үг/), ' and much longer');
    await user.click(screen.getByRole('button', { name: 'Үүсгэх' }));
    expect(await screen.findByRole('status')).toHaveTextContent('tuya бүртгэгдлээ.');
    expect(server.posts().at(-1)!.body).toEqual(
      { username: 'tuya', displayName: 'Туяа', role: 'official', password: 'short and much longer' });
    expect(await screen.findByRole('cell', { name: 'tuya' })).toBeInTheDocument();
  });

  it('shows the server refusal in the dialog', async () => {
    const user = userEvent.setup();
    open('/admin/accounts');
    await signIn(user, 'boldoo');
    await user.click(await screen.findByRole('button', { name: 'Шинэ бүртгэл' }));
    await user.type(screen.getByLabelText(/Нэвтрэх нэр/), 'dev1');
    await user.type(screen.getByLabelText('Харагдах нэр'), 'x');
    await user.type(screen.getByLabelText(/Анхны нууц үг/), 'long enough password');
    await user.click(screen.getByRole('button', { name: 'Үүсгэх' }));
    expect(await within(dialog()).findByRole('alert')).toHaveTextContent('Энэ нэвтрэх нэр бүртгэлтэй байна.');
  });

  it('offers no change to super-admins, one\'s own account included', async () => {
    const user = userEvent.setup();
    open('/admin/accounts');
    await signIn(user, 'boldoo');
    await screen.findByRole('cell', { name: 'dev1' });
    expect(within(row('boldoo')).queryAllByRole('button')).toHaveLength(0);
    expect(within(row('boldoo')).getByText('Та')).toBeInTheDocument();
    expect(within(row('sa2')).queryAllByRole('button')).toHaveLength(0);
    expect(within(row('dev1')).getAllByRole('button').length).toBeGreaterThan(0);
  });

  it('disables after a confirmation, changes a role, and enables again', async () => {
    const user = userEvent.setup();
    open('/admin/accounts');
    await signIn(user, 'boldoo');
    await user.click(await screen.findByRole('button', { name: 'dev1 идэвхгүй болгох' }));
    expect(dialog()).toHaveTextContent('одоогийн нэвтрэлт нь дуусна');
    await user.click(within(dialog()).getByRole('button', { name: 'Идэвхгүй болгох' }));
    await waitFor(() => expect(row('dev1')).toHaveTextContent('Идэвхгүй'));
    expect(server.posts().at(-1)!.path).toBe('/api/admin/accounts/dev1/disable');

    await user.click(screen.getByRole('button', { name: 'bat засах' }));
    await user.selectOptions(within(dialog()).getByLabelText('Эрх'), 'qa');
    await user.click(within(dialog()).getByRole('button', { name: 'Хадгалах' }));
    await waitFor(() => expect(row('bat')).toHaveTextContent('Хөгжүүлэгч (шалгалт)'));
    const patch = server.calls.find(c => c.method === 'PATCH')!;
    expect(patch.path).toBe('/api/admin/accounts/bat');
    expect(patch.body).toEqual({ role: 'qa' });
    expect(patch.headers['X-CSRF-TOKEN']).toBe('tok-1');

    await user.click(screen.getByRole('button', { name: 'old идэвхжүүлэх' }));
    await waitFor(() => expect(row('old')).toHaveTextContent('Идэвхтэй'));

    await user.click(screen.getByRole('link', { name: 'Бүртгэлийн түүх' }));
    expect(await screen.findByText('Идэвхжүүлсэн')).toBeInTheDocument();
    expect(screen.getByText('Эрх өөрчилсөн')).toBeInTheDocument();
    expect(screen.getByText('Идэвхгүй болгосон')).toBeInTheDocument();
  });

  it('shows who has a second factor and resets one after a confirmation', async () => {
    const user = userEvent.setup();
    open('/admin/accounts');
    await signIn(user, 'boldoo');
    await screen.findByRole('cell', { name: 'dev1' });
    expect(row('bat')).toHaveTextContent('Тохируулсан (');
    // dev1 has none yet: nothing to reset, set up at the next sign-in
    expect(row('dev1')).toHaveTextContent('Дараагийн нэвтрэлтээр тохируулна');
    expect(within(row('dev1')).queryByRole('button', { name: 'dev1 хоёр дахь алхмыг шинэчлэх' })).toBeNull();

    await user.click(screen.getByRole('button', { name: 'bat хоёр дахь алхмыг шинэчлэх' }));
    expect(dialog()).toHaveTextContent('дараагийн нэвтрэлтээр баталгаажуулах аппаа шинээр тохируулна');
    await user.click(within(dialog()).getByRole('button', { name: 'Шинэчлэх' }));
    expect(await screen.findByRole('status')).toHaveTextContent('bat-н хоёр дахь алхам шинэчлэгдлээ.');
    expect(server.posts().at(-1)!.path).toBe('/api/admin/accounts/bat/second-factor/reset');
    expect(server.posts().at(-1)!.headers['X-CSRF-TOKEN']).toBe('tok-1');
    await waitFor(() => expect(row('bat')).toHaveTextContent('Дараагийн нэвтрэлтээр тохируулна'));

    await user.click(screen.getByRole('link', { name: 'Бүртгэлийн түүх' }));
    expect(await screen.findByText('Хоёр дахь алхмыг шинэчилсэн')).toBeInTheDocument();
  });
});

describe('the question log', () => {
  beforeEach(() => start());

  it('opens a question only with a reason, then lists the reading', async () => {
    const user = userEvent.setup();
    open('/admin/questions');
    await signIn(user, 'boldoo');
    expect(screen.queryByText(QUESTIONS_TEXT[12])).not.toBeInTheDocument();

    await user.click(await screen.findByRole('button', { name: 'Асуулт 12 үзэх' }));
    expect(dialog()).toHaveTextContent('өөрчлөх боломжгүйгээр');
    await user.type(within(dialog()).getByRole('textbox'), 'шалгах');
    await user.click(within(dialog()).getByRole('button', { name: 'Шалтгаанаа бүртгээд үзэх' }));
    expect(within(dialog()).getByRole('alert')).toHaveTextContent('дор хаяж 10');
    expect(server.posts().filter(c => c.path.endsWith('/reveal'))).toHaveLength(0);

    await user.type(within(dialog()).getByRole('textbox'), ' — 12-р сарын гомдол');
    await user.click(within(dialog()).getByRole('button', { name: 'Шалтгаанаа бүртгээд үзэх' }));
    expect(await screen.findByTestId('question')).toHaveTextContent(QUESTIONS_TEXT[12]);
    expect(dialog()).toHaveTextContent('Үзсэн тань бүртгэгдлээ (тэмдэглэл #1)');
    expect(dialog()).toHaveTextContent('Согтуугаар жолоодсон.');
    expect(server.posts().at(-1)!.body).toEqual({ reason: 'шалгах — 12-р сарын гомдол' });

    await user.click(within(dialog()).getByRole('button', { name: 'Хаах' }));
    expect(screen.queryByText(QUESTIONS_TEXT[12])).not.toBeInTheDocument();
    const reads = screen.getByRole('button', { name: 'Асуулт 12 үзэх' }).closest('tr')!;
    expect(within(reads).getAllByRole('cell').at(-2)).toHaveTextContent('1');

    await user.click(screen.getByRole('link', { name: 'Үзсэн тэмдэглэл' }));
    expect(await screen.findByText('шалгах — 12-р сарын гомдол')).toBeInTheDocument();
    expect(screen.getByText('#12')).toBeInTheDocument();
  });

  it('says which check a refused answer failed', async () => {
    const user = userEvent.setup();
    open('/admin/questions');
    await signIn(user, 'boldoo');
    const refused = (await screen.findByRole('button', { name: 'Асуулт 11 үзэх' })).closest('tr')!;
    const reason = within(refused).getByTestId('refusal');
    expect(reason).toHaveTextContent('Хайлтад гараагүй заалтыг иш татсан');
    expect(reason).toHaveTextContent('zorchil:14.8');
    expect(reason.firstElementChild).toHaveAttribute('title', 'citation to a chunk no tool returned: zorchil:14.8');
    const served = screen.getByRole('button', { name: 'Асуулт 12 үзэх' }).closest('tr')!;
    expect(within(served).getByTestId('refusal')).toHaveTextContent('—');
  });

  it('labels every reason the validator gives, and shows an unknown one as it is', () => {
    expect(refusal('answer cut at the token limit')).toEqual({ label: 'Хариулт хэт урт болж тасарсан', detail: null });
    expect(refusal('figure in text not returned by calculatePenalty: 50 000 төгрөг'))
      .toEqual({ label: 'Торгуулийн хэрэгслээс ирээгүй дүн бичсэн', detail: '50 000 төгрөг' });
    expect(refusal('not Mongolian: Russian words').label).toBe('Монгол бус хэл холилдсон');
    expect(refusal('the answer only restates the question'))
      .toEqual({ label: 'Асуултыг давтахаас өөр юу ч хэлээгүй', detail: null });
    expect(refusal('something new')).toEqual({ label: 'something new', detail: null });
  });

  it('filters to answers that were not grounded', async () => {
    const user = userEvent.setup();
    open('/admin/questions');
    await signIn(user, 'boldoo');
    await screen.findByRole('button', { name: 'Асуулт 12 үзэх' });
    await user.click(screen.getByLabelText('Зөвхөн үндэслэлгүй хариулт'));
    await waitFor(() => expect(screen.queryByRole('button', { name: 'Асуулт 12 үзэх' })).not.toBeInTheDocument());
    expect(screen.getByRole('button', { name: 'Асуулт 11 үзэх' })).toBeInTheDocument();
    expect(server.gets('/api/admin/questions?').at(-1)!.path).toContain('ungroundedOnly=true');
  });
});

describe('one\'s own password', () => {
  it('checks the repeat, shows a wrong current password, then changes it', async () => {
    start(OFFICIAL);
    const user = userEvent.setup();
    open('/review');
    await signIn(user, 'bat');
    await user.click(await screen.findByRole('button', { name: 'Нууц үг' }));
    const fill = async (current: string, next: string, again: string) => {
      const fields: [RegExp, string][] =
        [[/^Одоогийн нууц үг/, current], [/^Шинэ нууц үг(?! дахин)/, next], [/^Шинэ нууц үг дахин/, again]];
      for (const [label, value] of fields) {
        const input = within(dialog()).getByLabelText(label);
        await user.clear(input);
        await user.type(input, value);
      }
      await user.click(within(dialog()).getByRole('button', { name: 'Солих' }));
    };
    await fill('pw', 'a long new password', 'a long new passwork');
    expect(within(dialog()).getByRole('alert')).toHaveTextContent('ижил');
    expect(server.posts().filter(c => c.path === '/api/auth/password')).toHaveLength(0);

    await fill('wrong', 'a long new password', 'a long new password');
    expect(await within(dialog()).findByRole('alert')).toHaveTextContent('Одоогийн нууц үг буруу байна.');

    // typing in the dialog does not work the desk
    const decided = server.posts().filter(c => c.path === '/api/review/decide').length;
    await fill('pw', 'a long new password 2', 'a long new password 2');
    expect(await screen.findByRole('dialog', { name: 'Нууц үг солигдлоо' })).toBeInTheDocument();
    expect(server.posts().filter(c => c.path === '/api/review/decide')).toHaveLength(decided);
    expect(server.posts().at(-1)!.body).toEqual({ current: 'pw', next: 'a long new password 2' });
  });
});
