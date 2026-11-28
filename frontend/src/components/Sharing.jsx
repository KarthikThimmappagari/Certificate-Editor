import { useEffect, useState } from 'react';
import toast from 'react-hot-toast';
import { Copy, Link2, Mail, RefreshCw, XCircle } from 'lucide-react';
import { useWorkspace, can } from '../workspace.jsx';
import { StatusBadge, errorText, fmtDate, useLoad } from './ui.jsx';

const EXPIRY = [[7, '7 days'], [30, '30 days'], [90, '90 days'], [0, 'No expiry']];
const copy = (t) => navigator.clipboard?.writeText(t).then(() => toast.success('Link copied'), () => {});

/** What a delivery status means, in words a sender understands. */
export function deliveryText(d) {
  const base = {
    QUEUED: 'Waiting to send', SENDING: 'Sending', SENT: 'Submitted to the mail server', LOGGED: 'Not sent: SMTP not configured (written to the server log)',
    FAILED: 'Failed', SKIPPED: 'Skipped: already sent to this address',
  }[d.status] || d.status;
  return base;
}

const PROVIDER = { DELIVERED: ['Delivered (confirmed by mail provider)', 'live'], BOUNCED: ['Bounced', 'danger'], DROPPED: ['Dropped by provider', 'danger'],
  DEFERRED: ['Delayed by provider', 'draft'], COMPLAINED: ['Marked as spam', 'danger'], OPENED: ['Opened', 'info'] };

/** Delivery attempts with their outcome, provider confirmation when reported, and retry for failures. */
export function DeliveryList({ deliveries, onChanged }) {
  const ws = useWorkspace();
  if (!deliveries?.length) return null;
  const retry = async (id) => {
    try { await ws.api.retryDelivery(id); toast.success('Queued again'); onChanged?.(); } catch (e) { toast.error(errorText(e)); }
  };
  return (
    <div>
      <h4 style={{ margin: '8px 0 4px' }}>E-mail deliveries</h4>
      <table className="table small"><tbody>{deliveries.map((d) => {
        const p = d.providerStatus && PROVIDER[d.providerStatus];
        return (
          <tr key={d.id}>
            <td>{d.email}{d.recipientName ? <div className="muted">{d.recipientName}</div> : null}</td>
            <td><StatusBadge status={d.status} /> {p && <span className={`badge ${p[1]}`}>{p[0]}</span>}
              <div className="muted">{deliveryText(d)}{d.attempts > 1 ? ` · ${d.attempts} attempts` : ''}</div>
              {d.error && <div className="text-error">{d.error}</div>}
              {d.providerDetail && <div className="muted">{d.providerDetail}</div>}</td>
            <td className="small">{fmtDate(d.sentAt || d.createdAt)}
              {d.shareLinkId && <div className="muted">link {d.linkRevokedAt ? 'withdrawn' : `opened ${d.linkOpened || 0}×`}</div>}</td>
            <td>{d.status === 'FAILED' && can(ws, 'SHARE') && <button type="button" className="btn small" onClick={() => retry(d.id)}><RefreshCw size={12} /> Retry</button>}</td>
          </tr>
        );
      })}</tbody></table>
    </div>
  );
}

/**
 * Share links for one certificate or document: create (shown once, with copy), list with state
 * and opens, withdraw. Downloads need an active link; the verification page is separate.
 */
export function SharePanel({ targetType, targetId, unavailable }) {
  const ws = useWorkspace();
  const { data: links, reload } = useLoad(() => ws.api.shares(targetType, targetId), [targetType, targetId]);
  const [days, setDays] = useState(30);
  const [label, setLabel] = useState('');
  const [created, setCreated] = useState(null);
  const canShare = can(ws, 'SHARE');
  const canWithdraw = canShare || can(ws, 'REVOKE');
  useEffect(() => setCreated(null), [targetId]);

  const create = async () => {
    try {
      const l = await ws.api.createShare({ targetType, targetId, label: label || null, expiresInDays: days });
      setCreated(l.url);
      copy(l.url);
      setLabel('');
      reload();
    } catch (e) { toast.error(errorText(e)); }
  };
  const withdraw = async (id) => {
    try { await ws.api.revokeShare(id); toast.success('Link withdrawn'); reload(); } catch (e) { toast.error(errorText(e)); }
  };
  return (
    <div className="share-panel">
      <h4 style={{ margin: '8px 0 4px' }}><Link2 size={14} /> Share links</h4>
      <p className="muted small">Anyone with an active link can download this {targetType === 'CERTIFICATE' ? 'certificate' : 'document'}.
        Withdraw a link at any time. {targetType === 'CERTIFICATE' && 'The QR code only opens the public verification page, never the file.'}</p>
      {canShare && !unavailable && (
        <div className="row-actions">
          <input placeholder="Label (optional), e.g. For HR records" value={label} onChange={(e) => setLabel(e.target.value)} style={{ maxWidth: 260 }} />
          <select value={days} onChange={(e) => setDays(Number(e.target.value))} aria-label="Link expiry" style={{ width: 'auto' }}>
            {EXPIRY.map(([v, l]) => <option key={v} value={v}>{v ? `Expires in ${l}` : l}</option>)}</select>
          <button type="button" className="btn small primary" onClick={create}><Link2 size={13} /> Create link</button>
        </div>)}
      {created && (
        <div className="alert ok small"><b>New link</b> (shown once; copied to the clipboard): <code className="break">{created}</code>
          <button type="button" className="icon-btn" title="Copy" onClick={() => copy(created)}><Copy size={13} /></button></div>)}
      {links?.length > 0 && (
        <table className="table small"><tbody>{links.map((l) => (
          <tr key={l.id}>
            <td>{l.label || (l.createdVia === 'EMAIL' ? 'E-mail' : 'Link')}{l.recipientEmail ? <div className="muted">{l.recipientEmail}</div> : null}</td>
            <td><span className={`badge ${l.state === 'ACTIVE' ? 'live' : l.state === 'EXPIRED' ? 'draft' : 'danger'}`}>{l.state.toLowerCase()}</span></td>
            <td className="small">{l.expiresAt ? `until ${fmtDate(l.expiresAt)}` : 'no expiry'} · opened {l.accessCount}×</td>
            <td className="small muted">{l.createdByName || ''} {fmtDate(l.createdAt)}</td>
            <td>{l.state === 'ACTIVE' && canWithdraw && <button type="button" className="btn small" onClick={() => withdraw(l.id)}><XCircle size={12} /> Withdraw</button>}</td>
          </tr>))}</tbody></table>)}
    </div>
  );
}

/** E-mail a document to one person, with a personal note and an expiring link. */
export function SendDocumentForm({ documentId, onSent }) {
  const ws = useWorkspace();
  const [f, setF] = useState({ email: '', name: '', note: '', expiresInDays: 30 });
  const [busy, setBusy] = useState(false);
  if (!can(ws, 'SHARE')) return null;
  const send = async () => {
    setBusy(true);
    try { await ws.api.sendDocument(documentId, f); toast.success(`Sending to ${f.email}`); setF({ ...f, email: '', name: '', note: '' }); onSent?.(); }
    catch (e) { toast.error(errorText(e)); } finally { setBusy(false); }
  };
  return (
    <div className="stack">
      <h4 style={{ margin: '8px 0 0' }}><Mail size={14} /> E-mail to a person</h4>
      <div className="form-grid">
        <label className="field"><span className="field-label">E-mail</span><input type="email" value={f.email} onChange={(e) => setF({ ...f, email: e.target.value })} /></label>
        <label className="field"><span className="field-label">Name (optional)</span><input value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} /></label>
        <label className="field" style={{ gridColumn: '1/-1' }}><span className="field-label">Message (optional)</span>
          <textarea rows={2} value={f.note} maxLength={1000} onChange={(e) => setF({ ...f, note: e.target.value })} /></label>
        <label className="field"><span className="field-label">Link expiry</span>
          <select value={f.expiresInDays} onChange={(e) => setF({ ...f, expiresInDays: Number(e.target.value) })}>
            {EXPIRY.map(([v, l]) => <option key={v} value={v}>{l}</option>)}</select></label>
      </div>
      <div><button type="button" className="btn primary" disabled={busy || !f.email} onClick={send}><Mail size={14} /> Send</button></div>
    </div>
  );
}
