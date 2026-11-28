import { useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { authApi } from '../api.js';
import { useAuth } from '../auth.jsx';
import { errorText } from '../components/ui.jsx';
import { AuthCard } from './Auth.jsx';

export default function Onboarding() {
  const { refresh, workspaces, signOut } = useAuth();
  const navigate = useNavigate();
  const [name, setName] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const submit = async (e) => {
    e.preventDefault();
    setBusy(true); setError('');
    try {
      const ws = await authApi.createWorkspace(name);
      await refresh();
      navigate(`/w/${ws.id}/templates`, { replace: true });
    } catch (err) { setError(errorText(err)); } finally { setBusy(false); }
  };
  return (
    <AuthCard title="Create a workspace" foot={workspaces.length
      ? <a href="/" onClick={(e) => { e.preventDefault(); navigate('/'); }}>Back to my workspaces</a>
      : <a href="/login" onClick={async (e) => { e.preventDefault(); await signOut(); navigate('/login'); }}>Sign out</a>}>
      <p className="muted">A workspace holds your organisation's templates, recipients and certificates. You'll be its owner and can invite your team.</p>
      <form className="stack" onSubmit={submit}>
        <label className="field"><span className="field-label">Organisation or team name</span>
          <input required maxLength={120} value={name} onChange={(e) => setName(e.target.value)} placeholder="e.g. Riverside Academy" /></label>
        {error && <div className="alert error">{error}</div>}
        <button type="submit" className="btn primary block" disabled={busy}>Create workspace</button>
      </form>
    </AuthCard>
  );
}
