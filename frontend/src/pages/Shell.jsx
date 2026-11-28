import { useCallback, useEffect, useMemo, useState } from 'react';
import { NavLink, Outlet, useNavigate, useParams } from 'react-router-dom';
import { Award, BookOpen, FileStack, Newspaper, History as HistoryIcon, LayoutTemplate, LogOut, Settings as SettingsIcon, Users, ChevronDown, Plus } from 'lucide-react';
import { useAuth } from '../auth.jsx';
import { wsApi } from '../api.js';
import { Spinner, errorText } from '../components/ui.jsx';
import { WorkspaceContext, can } from '../workspace.jsx';

const NAV = [
  { to: 'templates', label: 'Certificate templates', icon: LayoutTemplate },
  { to: 'brochures', label: 'Brochures', icon: Newspaper },
  { to: 'library', label: 'Library', icon: BookOpen },
  { to: 'recipients', label: 'Recipients', icon: Users },
  { to: 'issue', label: 'Issue certificates', icon: Award, perm: 'ISSUE' },
  { to: 'history', label: 'Issuance history', icon: HistoryIcon },
  { to: 'settings', label: 'Settings', icon: SettingsIcon },
];

/** Loads the workspace from the URL, enforces membership (the server does too) and draws the sidebar. */
export default function Shell({ bare, children }) {
  const { ws: wsId } = useParams();
  const { user, workspaces, signOut } = useAuth();
  const navigate = useNavigate();
  const api = useMemo(() => wsApi(wsId), [wsId]);
  const [ws, setWs] = useState(null);
  const [error, setError] = useState(null);
  const [menu, setMenu] = useState(false);

  const reload = useCallback(async () => {
    try {
      setWs(await api.workspace());
      setError(null);
      try { localStorage.setItem('ce.lastWorkspace', String(wsId)); } catch { /* storage unavailable */ }
    } catch (e) { setError(e); }
  }, [api, wsId]);
  useEffect(() => { setWs(null); reload(); }, [reload]);

  if (error) {
    return (
      <div className="pad center">
        <h2>Workspace unavailable</h2>
        <p className="muted">{errorText(error)}</p>
        <button type="button" className="btn primary" onClick={() => navigate('/')}>Go to my workspaces</button>
      </div>
    );
  }
  if (!ws) return <div className="center pad"><Spinner label="Loading workspace…" /></div>;
  const value = { ...ws, api, reload };

  if (bare) return <WorkspaceContext.Provider value={value}>{children}</WorkspaceContext.Provider>;

  return (
    <WorkspaceContext.Provider value={value}>
      <div className="shell">
        <aside className="sidebar">
          <div className="brand"><FileStack size={20} /> Certificate Editor</div>
          <div className="ws-switch">
            <button type="button" className="ws-button" onClick={() => setMenu(!menu)} aria-expanded={menu}>
              <span className="ws-name">{ws.name}</span>
              <span className="ws-role">{ws.role.toLowerCase()}</span>
              <ChevronDown size={14} />
            </button>
            {menu && (
              <div className="ws-menu" onMouseLeave={() => setMenu(false)}>
                {workspaces.map((w) => (
                  <button type="button" key={w.id} className={String(w.id) === String(wsId) ? 'active' : ''}
                    onClick={() => { setMenu(false); navigate(`/w/${w.id}/templates`); }}>{w.name}<span className="muted small"> · {w.role.toLowerCase()}</span></button>
                ))}
                <button type="button" onClick={() => navigate('/onboarding')}><Plus size={12} /> New workspace</button>
              </div>
            )}
          </div>
          <nav>
            {NAV.filter((n) => !n.perm || can(ws, n.perm)).map(({ to, label, icon: Icon }) => (
              <NavLink key={to} to={to} className={({ isActive }) => `nav-link${isActive ? ' active' : ''}`}><Icon size={16} /> {label}</NavLink>
            ))}
          </nav>
          <div className="sidebar-foot">
            <div className="small"><b>{user?.name}</b><div className="muted">{user?.email}</div></div>
            <button type="button" className="btn small ghost" onClick={async () => { await signOut(); navigate('/login'); }}>
              <LogOut size={14} /> Sign out
            </button>
          </div>
        </aside>
        <main className="main"><Outlet /></main>
      </div>
    </WorkspaceContext.Provider>
  );
}
