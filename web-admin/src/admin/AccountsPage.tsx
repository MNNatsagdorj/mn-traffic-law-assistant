// The review desk's accounts. A super-admin creates qa and official accounts,
// renames them, changes their role, resets a password or the second sign-in
// factor (a lost phone), disables and enables them. Super-admin accounts, one's own included, are changed in psql only
// (008_admin.sql); one's own password from the header.
import { useCallback, useEffect, useState } from 'react';
import * as api from '../api/client';
import { useAuth } from '../auth/AuthProvider';
import { when } from '../lib/events';
import { longEnough, PASSWORD_MIN, roleLabel } from '../lib/roles';
import { Dialog, Field, FIELD } from '../ui/Dialog';
import { Alert, BUTTON } from './AdminLayout';

type Open =
  | { kind: 'create' }
  | { kind: 'edit'; account: api.Account }
  | { kind: 'password'; account: api.Account }
  | { kind: 'disable'; account: api.Account }
  | { kind: 'factor'; account: api.Account }
  | null;

export function AccountsPage() {
  const { me } = useAuth();
  const [list, setList] = useState<api.Account[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [open, setOpen] = useState<Open>(null);
  const [notice, setNotice] = useState<string | null>(null);

  const load = useCallback(async () => {
    try {
      setList(await api.accounts());
      setError(null);
    } catch (e) {
      setError(api.messageOf(e));
    }
  }, []);
  useEffect(() => { void load(); }, [load]);

  const done = (message: string) => {
    setOpen(null);
    setNotice(message);
    void load();
  };

  const enable = async (a: api.Account) => {
    try {
      await api.setDisabled(a.username!, false);
      done(`${a.username} идэвхжлээ.`);
    } catch (e) {
      setError(api.messageOf(e));
    }
  };

  const managed = (a: api.Account) => a.role !== 'superadmin' && a.username !== me?.username;

  return (
    <>
      <Alert>{error}</Alert>
      <section aria-label="Бүртгэл" className="w-full max-w-[110ch] mx-auto p-4 sm:p-6">
        <div className="flex items-center gap-3 mb-3">
          <h2 className="text-[13px] font-semibold text-muted m-0">Хянагчдын бүртгэл</h2>
          <button type="button" onClick={() => { setNotice(null); setOpen({ kind: 'create' }); }}
                  className="ml-auto h-8 px-3 rounded-lg bg-primary text-white text-[12.5px] font-semibold hover:opacity-90 press">
            Шинэ бүртгэл
          </button>
        </div>
        {notice && <p role="status" className="m-0 mb-3 text-[13px] text-approve">{notice}</p>}
        <div className="bg-card border border-line rounded-card overflow-x-auto">
          <table className="w-full text-[13.5px] border-collapse">
            <thead>
              <tr className="text-left text-[12.5px] text-muted border-b border-line">
                <th className="font-medium px-4 py-2.5">Нэвтрэх нэр</th>
                <th className="font-medium px-4 py-2.5">Нэр</th>
                <th className="font-medium px-4 py-2.5">Эрх</th>
                <th className="font-medium px-4 py-2.5">Төлөв</th>
                <th className="font-medium px-4 py-2.5">Хоёр дахь алхам</th>
                <th className="px-4 py-2.5"><span className="sr-only">Үйлдэл</span></th>
              </tr>
            </thead>
            <tbody>
              {list?.map(a => (
                <tr key={a.username} className={'border-b border-line/70 last:border-0 ' + (a.disabledAt ? 'text-muted' : '')}>
                  <td className="px-4 py-2.5 font-mono text-[12.5px]">{a.username}</td>
                  <td className="px-4 py-2.5">{a.displayName}</td>
                  <td className="px-4 py-2.5">{roleLabel(a.role)}</td>
                  <td className="px-4 py-2.5 whitespace-nowrap">
                    {a.disabledAt ? `Идэвхгүй (${when(a.disabledAt)})` : 'Идэвхтэй'}
                  </td>
                  <td className="px-4 py-2.5 whitespace-nowrap">
                    {a.secondFactorSince ? `Тохируулсан (${when(a.secondFactorSince)})` : 'Дараагийн нэвтрэлтээр тохируулна'}
                  </td>
                  <td className="px-4 py-2 text-right whitespace-nowrap">
                    {managed(a) ? (
                      <span className="inline-flex gap-1.5">
                        <button type="button" className={BUTTON} onClick={() => setOpen({ kind: 'edit', account: a })}
                                aria-label={`${a.username} засах`}>Засах</button>
                        {!a.disabledAt && (
                          <button type="button" className={BUTTON} onClick={() => setOpen({ kind: 'password', account: a })}
                                  aria-label={`${a.username} нууц үг шинэчлэх`}>Нууц үг</button>
                        )}
                        {a.secondFactorSince && !a.disabledAt && (
                          <button type="button" className={BUTTON} onClick={() => setOpen({ kind: 'factor', account: a })}
                                  aria-label={`${a.username} хоёр дахь алхмыг шинэчлэх`}>Хоёр дахь алхам</button>
                        )}
                        {a.disabledAt
                          ? <button type="button" className={BUTTON} onClick={() => void enable(a)}
                                    aria-label={`${a.username} идэвхжүүлэх`}>Идэвхжүүлэх</button>
                          : <button type="button" className={BUTTON + ' text-reject'}
                                    onClick={() => setOpen({ kind: 'disable', account: a })}
                                    aria-label={`${a.username} идэвхгүй болгох`}>Идэвхгүй болгох</button>}
                      </span>
                    ) : (
                      <span className="text-[12.5px] text-muted">
                        {a.username === me?.username ? 'Та' : 'psql-ээр өөрчилнө'}
                      </span>
                    )}
                  </td>
                </tr>
              ))}
              {list?.length === 0 && (
                <tr><td colSpan={6} className="px-4 py-3 text-muted">Бүртгэл байхгүй байна.</td></tr>
              )}
              {!list && !error && (
                <tr><td colSpan={6} className="px-4 py-3 text-muted">Ачаалж байна…</td></tr>
              )}
            </tbody>
          </table>
        </div>
        <p className="mt-3 text-[12.5px] text-muted leading-relaxed">
          Эрх, нууц үг, хоёр дахь алхам өөрчлөгдсөн эсвэл идэвхгүй болсон бүртгэлийн нэвтрэлт дараагийн хүсэлтээр
          дуусна. Бүх ажилтан нууц үгийн дараа баталгаажуулах аппын кодоор нэвтэрнэ.
          Супер админ бүртгэлийг зөвхөн өгөгдлийн сангаас (psql) үүсгэж, өөрчилнө.
        </p>
      </section>

      {open?.kind === 'create' && <CreateDialog onDone={done} onCancel={() => setOpen(null)} />}
      {open?.kind === 'edit' && <EditDialog account={open.account} onDone={done} onCancel={() => setOpen(null)} />}
      {open?.kind === 'password' && <ResetDialog account={open.account} onDone={done} onCancel={() => setOpen(null)} />}
      {open?.kind === 'disable' && <DisableDialog account={open.account} onDone={done} onCancel={() => setOpen(null)} />}
      {open?.kind === 'factor' && <FactorDialog account={open.account} onDone={done} onCancel={() => setOpen(null)} />}
    </>
  );
}

type DialogProps = { onDone(message: string): void; onCancel(): void };

/** Runs a change; the server's refusal shows in the dialog. */
function useSubmit(onDone: (message: string) => void) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const run = async (action: () => Promise<unknown>, message: string) => {
    setBusy(true);
    setError(null);
    try {
      await action();
      onDone(message);
    } catch (e) {
      setError(api.messageOf(e));
    } finally {
      setBusy(false);
    }
  };
  return { busy, error, setError, run };
}

function RoleSelect({ value, onChange }: { value: api.DeskRole; onChange(r: api.DeskRole): void }) {
  return (
    <select className={FIELD} value={value} onChange={e => onChange(e.target.value as api.DeskRole)}>
      <option value="qa">{roleLabel('qa')}</option>
      <option value="official">{roleLabel('official')}</option>
    </select>
  );
}

function CreateDialog({ onDone, onCancel }: DialogProps) {
  const [username, setUsername] = useState('');
  const [displayName, setDisplayName] = useState('');
  const [role, setRole] = useState<api.DeskRole>('qa');
  const [password, setPassword] = useState('');
  const { busy, error, setError, run } = useSubmit(onDone);
  const submit = () => {
    if (!longEnough(password)) { setError(`Нууц үг дор хаяж ${PASSWORD_MIN} тэмдэгт байна.`); return; }
    const u = username.trim().toLowerCase();
    void run(() => api.createAccount({ username: u, displayName, role, password }), `${u} бүртгэгдлээ.`);
  };
  return (
    <Dialog title="Шинэ бүртгэл" submitLabel={busy ? 'Хадгалж байна…' : 'Үүсгэх'} busy={busy} error={error}
            onSubmit={submit} onCancel={onCancel}
            description="Нууц үгийг тухайн хүнд биечлэн өгөөд, анх нэвтэрмэгц өөрөө солихыг хүснэ үү.">
      <Field label="Нэвтрэх нэр" hint="Латин жижиг үсэг, тоо, . _ - (2–40)">
        <input className={FIELD} value={username} onChange={e => setUsername(e.target.value)} required
               autoCapitalize="none" spellCheck={false} autoComplete="off" />
      </Field>
      <Field label="Харагдах нэр">
        <input className={FIELD} value={displayName} onChange={e => setDisplayName(e.target.value)} required maxLength={80} />
      </Field>
      <Field label="Эрх"><RoleSelect value={role} onChange={setRole} /></Field>
      <Field label="Анхны нууц үг" hint={`Дор хаяж ${PASSWORD_MIN} тэмдэгт.`}>
        <input className={FIELD} type="password" autoComplete="new-password" value={password}
               onChange={e => setPassword(e.target.value)} required />
      </Field>
    </Dialog>
  );
}

function EditDialog({ account, onDone, onCancel }: DialogProps & { account: api.Account }) {
  const [displayName, setDisplayName] = useState(account.displayName ?? '');
  const [role, setRole] = useState<api.DeskRole>(account.role === 'official' ? 'official' : 'qa');
  const { busy, error, run } = useSubmit(onDone);
  const submit = () => {
    const change: { displayName?: string; role?: api.DeskRole } = {};
    if (displayName.trim() !== account.displayName) change.displayName = displayName;
    if (role !== account.role) change.role = role;
    if (!change.displayName && !change.role) { onCancel(); return; }
    void run(() => api.changeAccount(account.username!, change), `${account.username} шинэчлэгдлээ.`);
  };
  return (
    <Dialog title={`${account.username} засах`} submitLabel={busy ? 'Хадгалж байна…' : 'Хадгалах'} busy={busy}
            error={error} onSubmit={submit} onCancel={onCancel}
            description="Эрх өөрчлөгдвөл тухайн хүний одоогийн нэвтрэлт дуусна.">
      <Field label="Харагдах нэр">
        <input className={FIELD} value={displayName} onChange={e => setDisplayName(e.target.value)} required maxLength={80} />
      </Field>
      <Field label="Эрх"><RoleSelect value={role} onChange={setRole} /></Field>
    </Dialog>
  );
}

function ResetDialog({ account, onDone, onCancel }: DialogProps & { account: api.Account }) {
  const [password, setPassword] = useState('');
  const { busy, error, setError, run } = useSubmit(onDone);
  const submit = () => {
    if (!longEnough(password)) { setError(`Нууц үг дор хаяж ${PASSWORD_MIN} тэмдэгт байна.`); return; }
    void run(() => api.resetPassword(account.username!, password), `${account.username}-н нууц үг шинэчлэгдлээ.`);
  };
  return (
    <Dialog title={`${account.username}-н нууц үг шинэчлэх`} submitLabel={busy ? 'Хадгалж байна…' : 'Шинэчлэх'}
            busy={busy} error={error} onSubmit={submit} onCancel={onCancel}
            description="Тухайн хүний бүх нэвтрэлт дуусна. Шинэ нууц үгийг биечлэн өгөөд, өөрөө солихыг хүснэ үү.">
      <Field label="Шинэ нууц үг" hint={`Дор хаяж ${PASSWORD_MIN} тэмдэгт.`}>
        <input className={FIELD} type="password" autoComplete="new-password" value={password}
               onChange={e => setPassword(e.target.value)} required />
      </Field>
    </Dialog>
  );
}

function DisableDialog({ account, onDone, onCancel }: DialogProps & { account: api.Account }) {
  const { busy, error, run } = useSubmit(onDone);
  return (
    <Dialog title={`${account.username} идэвхгүй болгох уу?`} danger
            submitLabel={busy ? 'Хадгалж байна…' : 'Идэвхгүй болгох'} busy={busy} error={error}
            onSubmit={() => void run(() => api.setDisabled(account.username!, true), `${account.username} идэвхгүй боллоо.`)}
            onCancel={onCancel}
            description={`${account.displayName} нэвтэрч чадахгүй болж, одоогийн нэвтрэлт нь дуусна. `
              + 'Өмнө гаргасан шийдвэрүүд нь түүхэнд хэвээр үлдэнэ. Дараа нь дахин идэвхжүүлж болно.'} />
  );
}

function FactorDialog({ account, onDone, onCancel }: DialogProps & { account: api.Account }) {
  const { busy, error, run } = useSubmit(onDone);
  return (
    <Dialog title={`${account.username}-н хоёр дахь алхмыг шинэчлэх үү?`} danger
            submitLabel={busy ? 'Хадгалж байна…' : 'Шинэчлэх'} busy={busy} error={error}
            onSubmit={() => void run(() => api.resetSecondFactor(account.username!),
              `${account.username}-н хоёр дахь алхам шинэчлэгдлээ.`)}
            onCancel={onCancel}
            description={`Утсаа гээсэн, сольсон үед. ${account.displayName}-н одоогийн нэвтрэлт дуусч, дараагийн `
              + 'нэвтрэлтээр баталгаажуулах аппаа шинээр тохируулна. Хүсэлт тухайн хүнээс ирснийг биечлэн шалгана уу.'} />
  );
}
