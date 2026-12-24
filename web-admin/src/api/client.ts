// The one way this site talks to the backend. Types come from the backend's
// own API description (api/openapi.json → schema.d.ts, `npm run gen:api`), so
// a changed record there is a type error here.
//
// Every failure throws ApiError with a message for the reader, in
// Mongolian: the server's own message when it sent one.
import type { components } from './schema';

type Schemas = components['schemas'];
export type Me = Schemas['Me'];
export type LoginStep = Schemas['LoginStep'];
export type QueueRow = Schemas['QueueRow'];
export type Progress = Schemas['Progress'];
export type HistoryEvent = Schemas['HistoryEvent'];
export type Account = Schemas['Account'];
export type AccountEvent = Schemas['AccountEvent'];
export type QuestionRow = Schemas['QuestionRow'];
export type Access = Schemas['Access'];
export type Revealed = Schemas['Revealed'];
export type AnswerContract = Schemas['AnswerContract'];
export type FaqView = Schemas['FaqView'];
export type Faq = Schemas['Faq'];
export type FaqEvent = Schemas['FaqEvent'];
export type FaqProvision = Schemas['Provision'];
export type MatchTest = Schemas['MatchTest'];
export type Near = Schemas['Near'];
export type FaqText = { question: string; wordings: string[]; answer: string; chunkIds: string[] };
export type Kind = 'penalty' | 'deadline';
export type Action = 'qa_pass' | 'approve' | 'reject';
export type DeskRole = 'qa' | 'official';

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

async function request<T>(path: string, body?: Body, method?: 'POST' | 'PATCH' | 'PUT', retried = false): Promise<T> {
  const write = body !== undefined;
  if (write && !csrf) await me();
  const init: RequestInit = write
    ? {
        method: method ?? 'POST',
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
  if (r.status === 403 && !message && write && !retried) {
    await me();
    return request<T>(path, body, method, true);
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

const seg = (s: string) => encodeURIComponent(s);

// ---------------------------------------------------------------- auth

export async function me(): Promise<Me> {
  const m = await request<Me>('/api/auth/me');
  csrf = m.csrfHeader && m.csrfToken ? { header: m.csrfHeader, token: m.csrfToken } : null;
  return m;
}

/**
 * The password, the first of two steps: nothing is signed in yet. The answer
 * says whether to ask for a code or to set the authenticator app up first.
 * The session and its token change, so /me is read again.
 */
export async function login(username: string, password: string): Promise<LoginStep> {
  const step = await request<LoginStep>('/api/auth/login', { username, password });
  await me();
  return step;
}

/** The code from the authenticator app, the second step: signed in. */
export async function secondFactor(code: string): Promise<Me> {
  await request<void>('/api/auth/second-factor', { code });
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

/** One's own password; this session stays signed in, the account's others end. */
export function changePassword(current: string, next: string) {
  return request<void>('/api/auth/password', { current, next });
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

// ---------------------------------------------------------------- review: frequent questions
// Answers staff write and an official approves (011_faq.sql); the chat serves
// them in place of the model's. An edit and an approval name the text they
// were made on (writtenAt): changed since, the server refuses with 409.

export function faqs() {
  return request<FaqView[]>('/api/review/faq');
}

export function writeFaq(text: FaqText) {
  return request<FaqView>('/api/review/faq', text);
}

export function editFaq(id: number, text: FaqText, writtenAt: string) {
  return request<FaqView>(`/api/review/faq/${id}`, { ...text, writtenAt }, 'PUT');
}

export function approveFaq(id: number, writtenAt: string) {
  return request<FaqView>(`/api/review/faq/${id}/approve`, { writtenAt });
}

/** An approved answer back to draft, unedited: to approve it again, as after the law it cites changed. */
export function reopenFaq(id: number) {
  return request<FaqView>(`/api/review/faq/${id}/reopen`, {});
}

export function retireFaq(id: number) {
  return request<FaqView>(`/api/review/faq/${id}/retire`, {});
}

export function faqHistory(id: number) {
  return request<FaqEvent[]>(`/api/review/faq/${id}/history`);
}

/** Provisions to rest an answer on: a search, or one chunk id ("durem:2.1"). */
export function faqProvisions(q: string) {
  return request<FaqProvision[]>('/api/review/faq/provisions?' + query({ q }));
}

/** Which answers a question meets, and whether the chat would serve one. */
export function faqMatch(q: string) {
  return request<MatchTest>('/api/review/faq/match?' + query({ q }));
}

// ---------------------------------------------------------------- super-admin: accounts

export function accounts() {
  return request<Account[]>('/api/admin/accounts');
}

export function createAccount(a: { username: string; displayName: string; role: DeskRole; password: string }) {
  return request<Account>('/api/admin/accounts', a);
}

export function changeAccount(username: string, change: { displayName?: string; role?: DeskRole }) {
  return request<Account>('/api/admin/accounts/' + seg(username), change, 'PATCH');
}

export function resetPassword(username: string, password: string) {
  return request<void>(`/api/admin/accounts/${seg(username)}/password`, { password });
}

/** A lost or replaced phone: the account sets a new factor up at its next sign-in. */
export function resetSecondFactor(username: string) {
  return request<Account>(`/api/admin/accounts/${seg(username)}/second-factor/reset`, {});
}

export function setDisabled(username: string, disabled: boolean) {
  return request<Account>(`/api/admin/accounts/${seg(username)}/${disabled ? 'disable' : 'enable'}`, {});
}

export function accountEvents(p: { username?: string; before?: number; limit: number }) {
  return request<AccountEvent[]>('/api/admin/accounts/events?' + query(p));
}

// ---------------------------------------------------------------- super-admin: questions

export function questions(p: { before?: number; ungroundedOnly: boolean; limit: number }) {
  return request<QuestionRow[]>('/api/admin/questions?' + query(p));
}

/** Recorded by the server (who, when, why) before the question is sent. */
export function revealQuestion(id: number, reason: string) {
  return request<Revealed>(`/api/admin/questions/${id}/reveal`, { reason });
}

export function accessLog(p: { before?: number; limit: number }) {
  return request<Access[]>('/api/admin/questions/access?' + query(p));
}

export function messageOf(e: unknown): string {
  return e instanceof Error ? e.message : String(e);
}
