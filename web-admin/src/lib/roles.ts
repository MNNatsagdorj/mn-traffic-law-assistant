// Account roles (reviewer.role, 005 and 008) as the site words them, and where
// each role starts.
import type { Me } from '../api/client';

export const ROLE_LABEL: Record<string, string> = {
  qa: 'Хөгжүүлэгч (шалгалт)',
  official: 'Албан тушаалтан (баталгаа)',
  superadmin: 'Супер админ',
};

export const roleLabel = (role: string | null | undefined) => ROLE_LABEL[role ?? ''] ?? role ?? '';

export const isSuperAdmin = (me: Me | null | undefined) => me?.role === 'superadmin';

/** A super-admin manages accounts and reads the question log; the others review. */
export const homeOf = (me: Me | null | undefined) => (isSuperAdmin(me) ? '/admin/accounts' : '/review');

/** At least 12 characters (code points), as the server checks. */
export const PASSWORD_MIN = 12;
export const longEnough = (password: string) => [...password].length >= PASSWORD_MIN;
