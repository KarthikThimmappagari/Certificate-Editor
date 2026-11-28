import { useEffect, useState } from 'react';
import { Link, useNavigate, useParams, useSearchParams } from 'react-router-dom';
import { FileStack } from 'lucide-react';
import { authApi } from '../api.js';
import { useAuth } from '../auth.jsx';
import { errorText, Spinner } from '../components/ui.jsx';

export function AuthCard({ title, children, foot }) {
  return (
    <div className="auth-page">
      <div className="auth-card">
        <div className="brand big"><FileStack size={24} /> Certificate Editor</div>
        <h2>{title}</h2>
        {children}
      </div>
      {foot && <div className="auth-foot">{foot}</div>}
    </div>
  );
}

function Input({ label, ...props }) {
  return <label className="field"><span className="field-label">{label}</span><input {...props} /></label>;
}

const safeNext = (n) => (n && n.startsWith('/') && !n.startsWith('//') ? n : '/');

export function Login() {
  const [params] = useSearchParams();
  const { signedIn } = useAuth();
  const navigate = useNavigate();
  const [form, setForm] = useState({ email: '', password: '' });
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const submit = async (e) => {
    e.preventDefault();
    setBusy(true); setError('');
    try {
      signedIn(await authApi.login(form.email, form.password));
      navigate(safeNext(params.get('next')), { replace: true });
    } catch (err) { setError(errorText(err)); } finally { setBusy(false); }
  };
  return (
    <AuthCard title="Sign in" foot={<>New here? <Link to="/signup">Create an account</Link></>}>
      <form className="stack" onSubmit={submit}>
        <Input label="E-mail" type="email" autoComplete="email" required value={form.email} onChange={(e) => setForm({ ...form, email: e.target.value })} />
        <Input label="Password" type="password" autoComplete="current-password" required value={form.password} onChange={(e) => setForm({ ...form, password: e.target.value })} />
        {error && <div className="alert error">{error}</div>}
        <button type="submit" className="btn primary block" disabled={busy}>{busy ? 'Signing in…' : 'Sign in'}</button>
        <Link to="/forgot-password" className="small">Forgot your password?</Link>
      </form>
    </AuthCard>
  );
}

export function Signup() {
  const { signedIn } = useAuth();
  const navigate = useNavigate();
  const [params] = useSearchParams();
  const invite = params.get('invite');
  const [form, setForm] = useState({ name: '', email: params.get('email') || '', password: '' });
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [config, setConfig] = useState(null);
  useEffect(() => { authApi.config().then(setConfig).catch(() => {}); }, []);
  const submit = async (e) => {
    e.preventDefault();
    setBusy(true); setError('');
    try {
      const me = await authApi.signup({ ...form, inviteToken: invite || undefined });
      signedIn(me);
      navigate(me.workspaces?.length ? `/w/${me.workspaces[0].id}/templates` : '/onboarding', { replace: true });
    } catch (err) { setError(errorText(err)); } finally { setBusy(false); }
  };
  if (config && !config.signupAllowed && !invite) {
    return <AuthCard title="Invitation only" foot={<Link to="/login">Sign in</Link>}><p>Accounts on this site are created by invitation from a workspace owner.</p></AuthCard>;
  }
  return (
    <AuthCard title={invite ? 'Create your account to join' : 'Create your account'} foot={<>Already have an account? <Link to="/login">Sign in</Link></>}>
      <form className="stack" onSubmit={submit}>
        <Input label="Your name" autoComplete="name" required value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} />
        <Input label="E-mail" type="email" autoComplete="email" required readOnly={!!invite && !!params.get('email')} value={form.email}
          onChange={(e) => setForm({ ...form, email: e.target.value })} />
        <Input label="Password (at least 8 characters)" type="password" autoComplete="new-password" minLength={8} required value={form.password}
          onChange={(e) => setForm({ ...form, password: e.target.value })} />
        {error && <div className="alert error">{error}</div>}
        <button type="submit" className="btn primary block" disabled={busy}>{busy ? 'Creating…' : 'Create account'}</button>
      </form>
    </AuthCard>
  );
}

export function ForgotPassword() {
  const [email, setEmail] = useState('');
  const [sent, setSent] = useState(null);
  const [busy, setBusy] = useState(false);
  const submit = async (e) => {
    e.preventDefault();
    setBusy(true);
    try { setSent((await authApi.forgot(email)).message); } catch (err) { setSent(errorText(err)); } finally { setBusy(false); }
  };
  return (
    <AuthCard title="Reset your password" foot={<Link to="/login">Back to sign in</Link>}>
      {sent ? <div className="alert ok">{sent}</div> : (
        <form className="stack" onSubmit={submit}>
          <p className="muted">Enter your e-mail and we'll send a link to choose a new password.</p>
          <Input label="E-mail" type="email" autoComplete="email" required value={email} onChange={(e) => setEmail(e.target.value)} />
          <button type="submit" className="btn primary block" disabled={busy}>Send reset link</button>
        </form>
      )}
    </AuthCard>
  );
}

export function ResetPassword() {
  const [params] = useSearchParams();
  const { signedIn } = useAuth();
  const navigate = useNavigate();
  const [password, setPassword] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const submit = async (e) => {
    e.preventDefault();
    setBusy(true); setError('');
    try {
      signedIn(await authApi.reset(params.get('token'), password));
      navigate('/', { replace: true });
    } catch (err) { setError(errorText(err)); } finally { setBusy(false); }
  };
  return (
    <AuthCard title="Choose a new password" foot={<Link to="/forgot-password">Request a new link</Link>}>
      <form className="stack" onSubmit={submit}>
        <Input label="New password (at least 8 characters)" type="password" autoComplete="new-password" minLength={8} required value={password}
          onChange={(e) => setPassword(e.target.value)} />
        {error && <div className="alert error">{error}</div>}
        <button type="submit" className="btn primary block" disabled={busy}>Save and sign in</button>
        <p className="muted small">This signs you out everywhere else.</p>
      </form>
    </AuthCard>
  );
}

export function Invite() {
  const { token } = useParams();
  const { user, loading, refresh, signOut } = useAuth();
  const navigate = useNavigate();
  const [info, setInfo] = useState(null);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  useEffect(() => { authApi.invitation(token).then(setInfo).catch((e) => setError(errorText(e))); }, [token]);

  const accept = async () => {
    setBusy(true);
    try {
      const r = await authApi.acceptInvitation(token);
      await refresh();
      navigate(`/w/${r.workspaceId}/templates`, { replace: true });
    } catch (e) { setError(errorText(e)); } finally { setBusy(false); }
  };

  if (error) return <AuthCard title="Invitation" foot={<Link to="/">Home</Link>}><div className="alert error">{error}</div></AuthCard>;
  if (!info || loading) return <AuthCard title="Invitation"><Spinner label="Loading…" /></AuthCard>;
  const next = encodeURIComponent(`/invite/${token}`);
  return (
    <AuthCard title={`Join ${info.workspaceName}`}>
      <p>You've been invited as <b>{info.role.toLowerCase()}</b> ({info.email}).</p>
      {user ? (
        user.email === info.email
          ? <button type="button" className="btn primary block" disabled={busy} onClick={accept}>Accept invitation</button>
          : <div className="stack"><div className="alert error">You're signed in as {user.email}. This invitation is for {info.email}.</div>
              <button type="button" className="btn" onClick={signOut}>Sign out</button></div>
      ) : info.hasAccount ? (
        <Link className="btn primary block" to={`/login?next=${next}`}>Sign in to accept</Link>
      ) : (
        <Link className="btn primary block" to={`/signup?invite=${encodeURIComponent(token)}&email=${encodeURIComponent(info.email)}`}>Create account and join</Link>
      )}
    </AuthCard>
  );
}
