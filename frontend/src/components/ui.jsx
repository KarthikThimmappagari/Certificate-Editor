import { useCallback, useEffect, useRef, useState } from 'react';
import { createRoot } from 'react-dom/client';
import { Loader2, X } from 'lucide-react';

/** A readable message for an API error, including per-field details when there are a few. */
export function errorText(e) {
  if (!e) return '';
  const d = e.details;
  if (d && typeof d === 'object' && !Array.isArray(d)) {
    const flat = Object.values(d.fields || d).filter((v) => typeof v === 'string');
    if (flat.length && flat.length <= 4) return `${e.message} ${flat.join(' ')}`;
  }
  return e.message || String(e);
}

export function Modal({ title, onClose, children, wide, actions }) {
  useEffect(() => {
    const onKey = (e) => { if (e.key === 'Escape') onClose?.(); };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [onClose]);
  return (
    <div className="modal-backdrop" onMouseDown={(e) => { if (e.target === e.currentTarget) onClose?.(); }}>
      <div className={`modal${wide ? ' wide' : ''}`} role="dialog" aria-modal="true" aria-label={title}>
        <div className="modal-head">
          <h3>{title}</h3>
          {onClose && <button type="button" className="icon-btn" title="Close" onClick={onClose}><X size={16} /></button>}
        </div>
        <div className="modal-body">{children}</div>
        {actions && <div className="modal-actions">{actions}</div>}
      </div>
    </div>
  );
}

/** Promise-based confirmation; resolves to the typed text for prompts, true/false otherwise. */
export function confirmDialog({ title, message, confirmText = 'Confirm', danger, prompt, placeholder }) {
  return new Promise((resolve) => {
    const host = document.createElement('div');
    host.className = 'rd';
    document.body.appendChild(host);
    const root = createRoot(host);
    const done = (v) => { root.unmount(); host.remove(); resolve(v); };
    function Dialog() {
      const [text, setText] = useState('');
      const ref = useRef(null);
      useEffect(() => { ref.current?.focus(); }, []);
      return (
        <Modal title={title} onClose={() => done(false)} actions={<>
          <button type="button" className="btn ghost" onClick={() => done(false)}>Cancel</button>
          <button type="button" ref={prompt ? undefined : ref} className={`btn ${danger ? 'danger' : 'primary'}`}
            disabled={prompt && text.trim().length < 3} onClick={() => done(prompt ? text.trim() : true)}>{confirmText}</button>
        </>}>
          <p>{message}</p>
          {prompt && <textarea ref={ref} rows={3} value={text} placeholder={placeholder} onChange={(e) => setText(e.target.value)} />}
        </Modal>
      );
    }
    root.render(<Dialog />);
  });
}

export const Spinner = ({ label }) => <span className="spinner"><Loader2 size={16} className="spin" /> {label}</span>;

export function Empty({ icon: Icon, title, children }) {
  return (
    <div className="empty">
      {Icon && <Icon size={28} />}
      <h3>{title}</h3>
      {children && <div className="muted">{children}</div>}
    </div>
  );
}

export function PageHead({ title, sub, children }) {
  return (
    <div className="page-head">
      <div><h1>{title}</h1>{sub && <p className="muted">{sub}</p>}</div>
      <div className="row-actions">{children}</div>
    </div>
  );
}

export function StatusBadge({ status }) {
  const map = { ISSUED: 'live', REVOKED: 'danger', EXPIRED: 'draft', COMPLETED: 'live', COMPLETED_WITH_ERRORS: 'draft', RUNNING: 'info', QUEUED: 'info',
    PENDING_APPROVAL: 'draft', REJECTED: 'danger', SENT: 'live', LOGGED: 'info', SENDING: 'info', FAILED: 'danger' };
  return <span className={`badge ${map[status] || ''}`}>{String(status || '').replaceAll('_', ' ').toLowerCase()}</span>;
}

/** Loads data with an async function; reload() runs it again. */
export function useLoad(fn, deps) {
  const [state, setState] = useState({ data: null, loading: true, error: null });
  // eslint-disable-next-line react-hooks/exhaustive-deps
  const run = useCallback(fn, deps);
  const reload = useCallback(async () => {
    setState((s) => ({ ...s, loading: true }));
    try {
      const data = await run();
      setState({ data, loading: false, error: null });
    } catch (error) {
      setState((s) => ({ ...s, loading: false, error }));
    }
  }, [run]);
  useEffect(() => { reload(); }, [reload]);
  return { ...state, reload, setData: (data) => setState((s) => ({ ...s, data })) };
}

export const fmtDate = (iso) => (iso ? new Date(iso).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' }) : '');
export const fmtDay = (iso) => (iso ? new Date(iso).toLocaleDateString(undefined, { dateStyle: 'medium' }) : '');
