import type { ReactNode } from 'react';
import { BrowserRouter, Navigate, Route, Routes, useLocation } from 'react-router';
import { AccessLogPage } from './admin/AccessLogPage';
import { AccountEventsPage } from './admin/AccountEventsPage';
import { AccountsPage } from './admin/AccountsPage';
import { AdminLayout } from './admin/AdminLayout';
import { QuestionsPage } from './admin/QuestionsPage';
import { AuthProvider, useAuth } from './auth/AuthProvider';
import { LoginPage } from './auth/LoginPage';
import { homeOf } from './lib/roles';
import { DeskPage } from './review/DeskPage';
import { FaqPage } from './review/FaqPage';
import { HistoryPage } from './review/HistoryPage';
import { ReviewProvider } from './review/ReviewContext';
import { ReviewLayout } from './review/ReviewLayout';

const REVIEWERS = ['qa', 'official'];
const SUPERADMIN = ['superadmin'];

export function AppRoutes() {
  return (
    <AuthProvider>
      <Routes>
        <Route path="/login" element={<LoginPage />} />
        <Route element={<RequireStaff roles={REVIEWERS}><ReviewProvider><ReviewLayout /></ReviewProvider></RequireStaff>}>
          <Route path="/review" element={<DeskPage />} />
          <Route path="/review/history" element={<HistoryPage />} />
          <Route path="/review/faq" element={<FaqPage />} />
        </Route>
        <Route element={<RequireStaff roles={SUPERADMIN}><AdminLayout /></RequireStaff>}>
          <Route path="/admin/accounts" element={<AccountsPage />} />
          <Route path="/admin/accounts/events" element={<AccountEventsPage />} />
          <Route path="/admin/questions" element={<QuestionsPage />} />
          <Route path="/admin/questions/access" element={<AccessLogPage />} />
        </Route>
        <Route path="*" element={<RequireStaff roles={null}><Home /></RequireStaff>} />
      </Routes>
    </AuthProvider>
  );
}

/** Where this account starts: the desk for reviewers, accounts for a super-admin. */
function Home() {
  const { me } = useAuth();
  return <Navigate to={homeOf(me)} replace />;
}

/**
 * Signed in, and in one of {@code roles} (null: any). Another role goes to its
 * own start page; the server refuses it the API anyway.
 */
function RequireStaff({ roles, children }: { roles: string[] | null; children: ReactNode }) {
  const { me, error, retry } = useAuth();
  const location = useLocation();
  if (!me) {
    return (
      <div className="min-h-screen bg-page text-muted font-sans flex flex-col items-center justify-center gap-3 p-6">
        {error ? (
          <>
            <p role="alert" className="m-0 text-reject">{error}</p>
            <button type="button" onClick={retry} className="h-9 px-4 rounded-lg border border-line bg-card text-ink press">
              Дахин оролдох
            </button>
          </>
        ) : 'Ачаалж байна…'}
      </div>
    );
  }
  if (!me.authenticated) return <Navigate to="/login" replace state={{ from: location.pathname }} />;
  if (roles && !roles.includes(me.role ?? '')) {
    // An account with no known role would bounce between start pages.
    if (homeOf(me) === location.pathname) {
      return <p role="alert" className="m-6 text-reject">Энэ бүртгэлийн эрхэд тохирох хэсэг алга.</p>;
    }
    return <Navigate to={homeOf(me)} replace />;
  }
  return children;
}

export default function App() {
  return (
    <BrowserRouter>
      <AppRoutes />
    </BrowserRouter>
  );
}
