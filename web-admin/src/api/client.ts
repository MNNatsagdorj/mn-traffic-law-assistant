// The one way this site talks to the backend. Types come from the backend's
// own API description (api/openapi.json → schema.d.ts, `npm run gen:api`), so
// a changed record there is a type error here.
//
// Every failure throws ApiError with a message for the reviewer, in
// Mongolian: the server's own message when it sent one.
import type { components } from './schema';

type Schemas = components['schemas'];
export type Me = Schemas['Me'];
export type QueueRow = Schemas['QueueRow'];
export type Progress = Schemas['Progress'];
export type HistoryEvent = Schemas['HistoryEvent'];
export type Kind = 'penalty' | 'deadline';
export type Action = 'qa_pass' | 'approve' | 'reject';

export class ApiError extends Error {
  readonly status: number;
  constructor(message: string, status: number) {
    super(message);
    this.status = status;
  }
}

export const NETWORK_ERROR = 'Сервертэй холбогдож чадсангүй. Сүлжээгээ шалгаад дахин оролдоно уу.';
export const SESSION_ENDED = 'Нэвтрэлтийн хугацаа дууссан. Дахин нэвтэрнэ үү.';

// The CSRF token of the current session, from /api/auth/me. Sign-in and
// sign-out change the session, so both read /me again.
let csrf: { header: string; token: string } | null = null;
let signedOutListener: (() => void) | null = null;

/** Called when a staff-only request answers 401: the session has ended. */
export function onSignedOut(listener: (() => void) | null) {
  signedOutListener = listener;
}

type Body = Record<string, unknown>;

async function request<T>(path: string, body?: Body, retried = false): Promise<T> {
  const post = body !== undefined;
  if (post && !csrf) await me();
  const init: RequestInit = post
    ? {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', [csrf!.header]: csrf!.token },
        body: JSON.stringify(body),
      }
    : { headers: { Accept: 'application/json' } };
  let r: Response;
  try {
    r = await fetch(path, init);
  } catch {
    throw new ApiError(NETWORK_ERROR, 0);
  }
  const data = r.status === 204 ? null : await r.json().catch(() => null);
  if (r.ok) return data as T;

  const message: string | undefined = data && typeof data.message === 'string' ? data.message : undefined;
  if (r.status === 401 && !path.startsWith('/api/auth/')) {
    signedOutListener?.();
    throw new ApiError(SESSION_ENDED, 401);
  }
  // A 403 without our message is the CSRF check (the token went stale with
  // its session): read a fresh one and try once more. A 403 with a message
  // is a role refusal, which a retry would not change.
  if (r.status === 403 && !message && post && !retried) {
    await me();
    return request<T>(path, body, true);
  }
  throw new ApiError(message ?? `Алдаа гарлаа (HTTP ${r.status}).`, r.status);
}

function query(params: Record<string, string | number | boolean | null | undefined>) {
  const q = new URLSearchParams();
  for (const [k, v] of Object.entries(params)) {
    if (v !== undefined && v !== null && v !== '' && v !== false) q.set(k, String(v));
  }
  return q.toString();
}

// ---------------------------------------------------------------- auth

export async function me(): Promise<Me> {
  const m = await request<Me>('/api/auth/me');
  csrf = m.csrfHeader && m.csrfToken ? { header: m.csrfHeader, token: m.csrfToken } : null;
  return m;
}

export async function login(username: string, password: string): Promise<Me> {
  await request<void>('/api/auth/login', { username, password });
  return me();
}

export async function logout(): Promise<Me> {
  try {
    await request<void>('/api/auth/logout', {});
  } finally {
    csrf = null;
  }
  return me();
}

// ---------------------------------------------------------------- review

export function queue(kind: Kind | '', limit = 80) {
  return request<QueueRow[]>('/api/review/queue?' + query({ limit, kind }));
}

export function progress() {
  return request<Progress[]>('/api/review/progress');
}

export function decide(d: { kind: string; rowId: number; action: Action; reason: string | null }) {
  return request<void>('/api/review/decide', d);
}

export function undo(d: { kind: string; rowId: number; action: Action }) {
  return request<void>('/api/review/undo', d);
}

export function history(p: { kind: Kind | ''; mine: boolean; before?: number; limit: number }) {
  return request<HistoryEvent[]>('/api/review/history?' + query(p));
}

export function provisionHistory(kind: string, rowId: number) {
  return request<HistoryEvent[]>('/api/review/history/provision?' + query({ kind, rowId }));
}

export function messageOf(e: unknown): string {
  return e instanceof Error ? e.message : String(e);
}
