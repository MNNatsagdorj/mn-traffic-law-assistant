import { BrowserRouter, Navigate, Route, Routes } from 'react-router';
import { AskProvider } from './ask/AskContext';
import { AskPage } from './ask/AskPage';
import { FinesPage } from './books/FinesPage';
import { RulesPage } from './books/RulesPage';
import { HelpPage } from './help/HelpPage';
import { LawsProvider } from './laws/LawsContext';
import { Shell } from './ui/Shell';

/**
 * The citizen site: no sign-in, four pages. The thread and the list of laws
 * live above the routes, so reading the rules or the help page does not lose
 * an answer.
 */
export function AppRoutes() {
  return (
    <LawsProvider>
      <AskProvider>
        <Routes>
          <Route element={<Shell />}>
            <Route path="/" element={<AskPage />} />
            <Route path="/rules" element={<RulesPage />} />
            <Route path="/fines" element={<FinesPage />} />
            <Route path="/help" element={<HelpPage />} />
          </Route>
          <Route path="*" element={<Navigate to="/" replace />} />
        </Routes>
      </AskProvider>
    </LawsProvider>
  );
}

export default function App() {
  return (
    <BrowserRouter>
      <AppRoutes />
    </BrowserRouter>
  );
}
