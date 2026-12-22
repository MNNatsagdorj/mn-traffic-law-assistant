import type { ReactNode } from 'react';
import { BrowserRouter, Navigate, Route, Routes, useLocation } from 'react-router';
import { AuthProvider, useAuth } from './auth/AuthProvider';
import { LoginPage } from './auth/LoginPage';
import { DeskPage } from './review/DeskPage';
import { HistoryPage } from './review/HistoryPage';
import { ReviewProvider } from './review/ReviewContext';
import { ReviewLayout } from './review/ReviewLayout';

export function AppRoutes() {
  return (
    <AuthProvider>
      <Routes>
        <Route path="/login" element={<LoginPage />} />
        <Route element={<RequireStaff><ReviewProvider><ReviewLayout /></ReviewProvider></RequireStaff>}>
          <Route path="/review" element={<DeskPage />} />
          <Route path="/review/history" element={<HistoryPage />} />
        </Route>
        <Route path="*" element={<Navigate to="/review" replace />} />
      </Routes>
    </AuthProvider>
  );
}

function RequireStaff({ children }: { children: ReactNode }) {
  const { me, error, retry } = useAuth();
  const location = useLocation();
  if (!me) {
    return (
      <div className="min-h-screen bg-page text-muted font-sans flex flex-col items-center justify-center gap-3 p-6">
        {error ? (
          <>
            <p role="alert" className="m-0 text-reject">{error}</p>
            <button type="button" onClick={retry} className="h-9 px-4 rounded-lg border border-line bg-card text-ink">
              Дахин оролдох
            </button>
          </>
        ) : 'Ачаалж байна…'}
      </div>
    );
  }
  if (!me.authenticated) return <Navigate to="/login" replace state={{ from: location.pathname }} />;
  return children;
}

export default function App() {
  return (
    <BrowserRouter>
      <AppRoutes />
    </BrowserRouter>
  );
}
