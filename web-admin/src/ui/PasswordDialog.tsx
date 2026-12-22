import { useState } from 'react';
import * as api from '../api/client';
import { longEnough, PASSWORD_MIN } from '../lib/roles';
import { Dialog, Field, FIELD } from './Dialog';

/** One's own password. This session stays signed in; the account's others end. */
export function PasswordDialog({ onClose }: { onClose(): void }) {
  const [current, setCurrent] = useState('');
  const [next, setNext] = useState('');
  const [again, setAgain] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [done, setDone] = useState(false);

  if (done) {
    return (
      <Dialog title="Нууц үг солигдлоо" submitLabel={null} onCancel={onClose}
              description="Энэ төхөөрөмж дээр нэвтэрсэн хэвээр байна. Бусад төхөөрөмж дээрх нэвтрэлт дараагийн хүсэлтээр дуусна." />
    );
  }

  const submit = async () => {
    if (!longEnough(next)) { setError(`Шинэ нууц үг дор хаяж ${PASSWORD_MIN} тэмдэгт байна.`); return; }
    if (next !== again) { setError('Шинэ нууц үг хоёр удаа ижил бичигдээгүй байна.'); return; }
    setBusy(true);
    setError(null);
    try {
      await api.changePassword(current, next);
      setDone(true);
    } catch (e) {
      setError(api.messageOf(e));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Dialog title="Нууц үг солих" submitLabel={busy ? 'Сольж байна…' : 'Солих'} busy={busy} error={error}
            onSubmit={() => void submit()} onCancel={onClose}>
      <Field label="Одоогийн нууц үг">
        <input className={FIELD} type="password" autoComplete="current-password" required
               value={current} onChange={e => setCurrent(e.target.value)} />
      </Field>
      <Field label="Шинэ нууц үг" hint={`Дор хаяж ${PASSWORD_MIN} тэмдэгт. Урт хэллэг хамгийн найдвартай.`}>
        <input className={FIELD} type="password" autoComplete="new-password" required
               value={next} onChange={e => setNext(e.target.value)} />
      </Field>
      <Field label="Шинэ нууц үг дахин">
        <input className={FIELD} type="password" autoComplete="new-password" required
               value={again} onChange={e => setAgain(e.target.value)} />
      </Field>
    </Dialog>
  );
}
