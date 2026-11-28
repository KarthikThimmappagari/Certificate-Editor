import { Navigate, Route, Routes, useLocation } from 'react-router-dom';
import { AuthProvider, useAuth } from './auth.jsx';
import { Spinner } from './components/ui.jsx';
import { Login, Signup, ForgotPassword, ResetPassword, Invite } from './pages/Auth.jsx';
import Onboarding from './pages/Onboarding.jsx';
import Verify from './pages/Verify.jsx';
import Shell from './pages/Shell.jsx';
import TemplateList from './pages/TemplateList.jsx';
import Designer from './pages/Designer.jsx';
import Recipients from './pages/Recipients.jsx';
import Issue from './pages/Issue.jsx';
import History from './pages/History.jsx';
import Settings from './pages/Settings.jsx';
import Library from './pages/Library.jsx';
import DocumentPage from './pages/Document.jsx';
import SharePage from './pages/Share.jsx';

function RequireUser({ children }) {
  const { loading, user } = useAuth();
  const loc = useLocation();
  if (loading) return <div className="center pad"><Spinner label="Loading…" /></div>;
  if (!user) return <Navigate to={`/login?next=${encodeURIComponent(loc.pathname + loc.search)}`} replace />;
  return children;
}

function Home() {
  const { loading, user, workspaces } = useAuth();
  if (loading) return <div className="center pad"><Spinner label="Loading…" /></div>;
  if (!user) return <Navigate to="/login" replace />;
  let last = null;
  try { last = localStorage.getItem('ce.lastWorkspace'); } catch { /* storage unavailable */ }
  const ws = workspaces.find((w) => String(w.id) === last) || workspaces[0];
  return <Navigate to={ws ? `/w/${ws.id}/templates` : '/onboarding'} replace />;
}

export default function App() {
  return (
    <div className="rd app">
      <AuthProvider>
        <Routes>
          <Route path="/" element={<Home />} />
          <Route path="/login" element={<Login />} />
          <Route path="/signup" element={<Signup />} />
          <Route path="/forgot-password" element={<ForgotPassword />} />
          <Route path="/reset-password" element={<ResetPassword />} />
          <Route path="/invite/:token" element={<Invite />} />
          <Route path="/v/:code" element={<Verify />} />
          <Route path="/s/:token" element={<SharePage />} />
          <Route path="/onboarding" element={<RequireUser><Onboarding /></RequireUser>} />
          <Route path="/w/:ws/templates/:id" element={<RequireUser><Shell bare><Designer /></Shell></RequireUser>} />
          <Route path="/w/:ws" element={<RequireUser><Shell /></RequireUser>}>
            <Route index element={<Navigate to="templates" replace />} />
            <Route path="templates" element={<TemplateList />} />
            <Route path="brochures" element={<TemplateList docType="BROCHURE" />} />
            <Route path="library" element={<Library />} />
            <Route path="documents/:docId" element={<DocumentPage />} />
            <Route path="recipients" element={<Recipients />} />
            <Route path="issue" element={<Issue />} />
            <Route path="history" element={<History />} />
            <Route path="settings" element={<Settings />} />
          </Route>
          <Route path="*" element={<Navigate to="/" replace />} />
        </Routes>
      </AuthProvider>
    </div>
  );
}
