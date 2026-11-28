import { useEffect, useState } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import toast from 'react-hot-toast';
import { Ban, Check, Download, ExternalLink, FileText, Mail, RotateCcw, Search, X } from 'lucide-react';
import { useWorkspace, can } from '../workspace.jsx';
import { useAuth } from '../auth.jsx';
import { DeliverySummary } from './Issue.jsx';
import { Empty, Modal, PageHead, Spinner, StatusBadge, confirmDialog, errorText, fmtDate, useLoad } from '../components/ui.jsx';

const PAGE = 50;

export default function History() {
  const [params, setParams] = useSearchParams();
  const tab = params.get('tab') || 'certificates';
  const setTab = (t) => { const p = new URLSearchParams(params); p.set('tab', t); setParams(p, { replace: true }); };
  return (
    <div className="page">
      <PageHead title="Issuance history" sub="Every issued certificate with its exact template version, values and original PDF." />
      <div className="segmented" style={{ marginBottom: 16 }}>
        <button type="button" className={tab === 'certificates' ? 'active' : ''} onClick={() => setTab('certificates')}>Certificates</button>
        <button type="button" className={tab === 'batches' ? 'active' : ''} onClick={() => setTab('batches')}>Batches</button>
      </div>
      {tab === 'certificates' ? <Certificates /> : <Batches onOpen={(id) => setParams({ tab: 'certificates', job: String(id) })} />}
    </div>
  );
}

function Certificates() {
  const ws = useWorkspace();
  const [params, setParams] = useSearchParams();
  const [filters, setFilters] = useState({ q: '', templateId: '', status: '', from: '', to: '', expiringWithinDays: params.get('renewals') || '' });
  const [page, setPage] = useState(0);
  const [data, setData] = useState(null);
  const [open, setOpen] = useState(null);
  const jobId = params.get('job') || '';
  const { data: templates } = useLoad(() => ws.api.templates(), [ws.id]);
  const load = () => ws.api.certificates({ ...filters, jobId, page, size: PAGE }).then(setData).catch((e) => toast.error(errorText(e)));
  useEffect(() => { const t = setTimeout(load, 200); return () => clearTimeout(t); }, [filters, page, jobId, ws.id]); // eslint-disable-line react-hooks/exhaustive-deps
  const set = (k, v) => { setFilters({ ...filters, [k]: v }); setPage(0); };

  return (
    <>
      <div className="filters">
        <div className="search"><Search size={14} /><input placeholder="Number, name or e-mail" value={filters.q} onChange={(e) => set('q', e.target.value)} /></div>
        <select value={filters.templateId} onChange={(e) => set('templateId', e.target.value)} aria-label="Template">
          <option value="">All templates</option>{(templates || []).map((t) => <option key={t.id} value={t.id}>{t.name}</option>)}</select>
        <select value={filters.status} onChange={(e) => set('status', e.target.value)} aria-label="Status">
          <option value="">Any status</option><option value="ISSUED">Valid</option><option value="EXPIRED">Expired</option><option value="REVOKED">Revoked</option></select>
        <select value={filters.expiringWithinDays} onChange={(e) => set('expiringWithinDays', e.target.value)} aria-label="Renewals due">
          <option value="">Any expiry</option><option value="30">Expiring in 30 days</option><option value="60">Expiring in 60 days</option><option value="90">Expiring in 90 days</option></select>
        <input type="date" aria-label="From" value={filters.from} onChange={(e) => set('from', e.target.value)} style={{ width: 'auto' }} />
        <input type="date" aria-label="To" value={filters.to} onChange={(e) => set('to', e.target.value)} style={{ width: 'auto' }} />
        {jobId && <span className="chip">Batch #{jobId} <button type="button" className="icon-btn" onClick={() => { params.delete('job'); setParams(params); }}>×</button></span>}
        {jobId && <a className="btn small" href={ws.api.jobZipUrl(jobId)}><Download size={13} /> ZIP</a>}
        <a className="btn small" href={ws.api.certificatesCsvUrl({ ...filters, jobId })} title="Export the filtered list. Filter to one template to get a file you can upload again as a batch (e.g. for renewals).">
          <Download size={13} /> Export CSV</a>
      </div>
      {!data ? <Spinner /> : !data.items.length ? <Empty icon={FileText} title="No certificates found" /> : (
        <>
          <table className="table">
            <thead><tr><th>Number</th><th>Recipient</th><th>Template</th><th>Issued</th><th>Expires</th><th>Status</th><th /></tr></thead>
            <tbody>{data.items.map((c) => (
              <tr key={c.id} className="clickable" onClick={() => setOpen(c.id)}>
                <td className="mono"><b>{c.certificateNo}</b></td>
                <td>{c.recipientName}<div className="muted small">{c.recipientEmail}</div></td>
                <td>{c.templateName} <span className="muted small">v{c.versionNo}</span></td>
                <td className="small">{fmtDate(c.issuedAt)}</td>
                <td className="small">{c.expiresOn || <span className="muted">—</span>}</td>
                <td><StatusBadge status={c.status} /></td>
                <td onClick={(e) => e.stopPropagation()}><a className="icon-btn" title="Download PDF" href={ws.api.certificatePdfUrl(c.id)}><Download size={15} /></a></td>
              </tr>))}</tbody>
          </table>
          <div className="pager">
            <span className="muted small">{data.total} certificate(s)</span>
            <button type="button" className="btn small" disabled={page === 0} onClick={() => setPage(page - 1)}>Previous</button>
            <button type="button" className="btn small" disabled={(page + 1) * PAGE >= data.total} onClick={() => setPage(page + 1)}>Next</button>
          </div>
        </>
      )}
      {open && <Detail id={open} onClose={() => setOpen(null)} onChanged={load} />}
    </>
  );
}

function Detail({ id, onClose, onChanged }) {
  const ws = useWorkspace();
  const { data: c, setData } = useLoad(() => ws.api.certificate(id), [id]);
  const { data: deliveries, reload: reloadDeliveries } = useLoad(() => ws.api.deliveries(id), [id]);
  const [sendTo, setSendTo] = useState(null);
  useEffect(() => {
    if (!deliveries?.some((d) => d.status === 'QUEUED' || d.status === 'SENDING')) return undefined;
    const t = setTimeout(reloadDeliveries, 1500);
    return () => clearTimeout(t);
  }, [deliveries, reloadDeliveries]);
  const send = async () => {
    try { await ws.api.send(c.id, sendTo); setSendTo(null); reloadDeliveries(); toast.success('E-mail queued'); } catch (e) { toast.error(errorText(e)); }
  };
  const revoke = async () => {
    const reason = await confirmDialog({ title: `Revoke ${c.certificateNo}`, message: 'The verification page will show it as revoked. This cannot be undone.',
      confirmText: 'Revoke certificate', danger: true, prompt: true, placeholder: 'Reason (recorded, not shown publicly)' });
    if (!reason) return;
    try { setData(await ws.api.revoke(c.id, reason)); onChanged(); toast.success('Revoked'); } catch (e) { toast.error(errorText(e)); }
  };
  return (
    <Modal title={c ? `Certificate ${c.certificateNo}` : 'Certificate'} onClose={onClose} wide>
      {!c ? <Spinner /> : (
        <div className="stack">
          <div className="row-actions">
            <StatusBadge status={c.status} />
            <span className="muted small">Issued {fmtDate(c.issuedAt)} · {c.templateName} v{c.templateVersion}{c.jobId ? ` · batch #${c.jobId}` : ''}</span>
          </div>
          <div className="muted small">
            {c.expiresOn ? <>{c.status === 'EXPIRED' ? 'Expired' : 'Valid until'} <b>{c.expiresOn}</b> · </> : 'Does not expire · '}
            Verification page opened {c.verifyCount || 0} time(s){c.lastVerifiedAt ? `, last ${fmtDate(c.lastVerifiedAt)}` : ''}
          </div>
          {c.status === 'REVOKED' && <div className="alert error">Revoked {fmtDate(c.revokedAt)}: {c.revokeReason}</div>}
          <dl className="kv">{Object.entries(c.values || {}).map(([k, v]) => <span key={k} style={{ display: 'contents' }}><dt>{k}</dt><dd>{String(v).startsWith('asset:') ? '(image)' : String(v) || '—'}</dd></span>)}</dl>
          <p className="muted small mono">PDF SHA-256 {c.pdfSha256}</p>
          <div className="row-actions">
            <a className="btn primary" href={ws.api.certificatePdfUrl(c.id)}><Download size={14} /> Download original PDF</a>
            <a className="btn" href={ws.api.certificatePdfUrl(c.id, true)} target="_blank" rel="noreferrer"><ExternalLink size={14} /> Open</a>
            {c.verifyUrl && <a className="btn" href={c.verifyUrl} target="_blank" rel="noreferrer">Verification page</a>}
            {can(ws, 'ISSUE') && c.status !== 'REVOKED' && <button type="button" className="btn" onClick={() => setSendTo(c.recipientEmail || '')}><Mail size={14} /> E-mail</button>}
            {can(ws, 'ISSUE') && c.status !== 'REVOKED' && (
              <Link className="btn" to={`/w/${ws.id}/issue?template=${c.templateId}&mode=single&renew=${c.id}`} title="Issue a new certificate with these details"><RotateCcw size={14} /> Renew</Link>)}
            <div className="spacer" />
            {can(ws, 'REVOKE') && c.status !== 'REVOKED' && <button type="button" className="btn danger" onClick={revoke}><Ban size={14} /> Revoke</button>}
          </div>
          {sendTo !== null && (
            <div className="row-actions">
              <input type="email" value={sendTo} placeholder="recipient@example.com" onChange={(e) => setSendTo(e.target.value)} aria-label="Send to" />
              <button type="button" className="btn primary" onClick={send}>Send</button>
              <button type="button" className="btn ghost" onClick={() => setSendTo(null)}>Cancel</button>
            </div>)}
          {deliveries?.length > 0 && (
            <div>
              <h4 style={{ margin: '8px 0 4px' }}>E-mail deliveries</h4>
              <table className="table small"><tbody>{deliveries.map((d) => (
                <tr key={d.id}><td>{d.email}</td><td><StatusBadge status={d.status} /></td>
                  <td className="small">{d.sentAt ? fmtDate(d.sentAt) : fmtDate(d.createdAt)}{d.attempts > 1 ? ` · ${d.attempts} attempts` : ''}</td>
                  <td className="small text-error">{d.status === 'LOGGED' ? <span className="muted">SMTP not configured: written to the server log</span> : d.error}</td></tr>))}</tbody></table>
            </div>)}
        </div>
      )}
    </Modal>
  );
}

function Batches({ onOpen }) {
  const ws = useWorkspace();
  const { data, reload } = useLoad(() => ws.api.jobs(), [ws.id]);
  const [review, setReview] = useState(null);
  const [mail, setMail] = useState(null);
  useEffect(() => {
    if (!data?.some((j) => j.status === 'QUEUED' || j.status === 'RUNNING')) return undefined;
    const t = setTimeout(reload, 1500);
    return () => clearTimeout(t);
  }, [data, reload]);
  const pending = (data || []).filter((j) => j.status === 'PENDING_APPROVAL');
  if (!data) return <Spinner />;
  if (!data.length) return <Empty icon={FileText} title="No batches yet">Batches you issue from a file appear here.</Empty>;
  return (
    <>
    {pending.length > 0 && (
      <div className="alert warn" style={{ marginBottom: 12 }}>
        {pending.length} batch(es) waiting for approval.{can(ws, 'APPROVE') ? ' Review them below.' : ' A workspace owner has to approve them.'}
      </div>)}
    <table className="table">
      <thead><tr><th>Batch</th><th>Template</th><th>Progress</th><th>Status</th><th>Started</th><th /></tr></thead>
      <tbody>{data.map((j) => (
        <tr key={j.id}>
          <td>#{j.id} <span className="muted small">{j.createdVia === 'API' ? 'via API' : j.createdByName || ''}</span></td>
          <td>{j.templateName} <span className="muted small">v{j.versionNo}</span></td>
          <td className="small">{j.succeeded}/{j.total} issued{j.failed ? `, ${j.failed} failed` : ''}</td>
          <td><StatusBadge status={j.status} />{j.status === 'REJECTED' && j.decisionNote && <div className="muted small">{j.decisionNote}</div>}</td>
          <td className="small">{fmtDate(j.createdAt)}</td>
          <td className="nowrap">
            {j.status === 'PENDING_APPROVAL'
              ? <button type="button" className="btn small primary" onClick={() => setReview(j.id)}>Review</button>
              : <button type="button" className="btn small" onClick={() => onOpen(j.id)}>Certificates</button>}
            {j.succeeded > 0 && <button type="button" className="icon-btn" title="E-mail delivery" onClick={() => setMail(j.id)}><Mail size={15} /></button>}
            {j.succeeded > 0 && <a className="icon-btn" title="Download ZIP" href={ws.api.jobZipUrl(j.id)}><Download size={15} /></a>}
          </td>
        </tr>))}</tbody>
    </table>
    {review && <ApprovalReview id={review} onClose={() => setReview(null)} onDone={() => { setReview(null); reload(); }} />}
    {mail && <BatchMail id={mail} onClose={() => setMail(null)} />}
    </>
  );
}

function BatchMail({ id, onClose }) {
  const ws = useWorkspace();
  const { data: job, setData, reload } = useLoad(() => ws.api.job(id), [id]);
  useEffect(() => {
    if (!job?.delivery?.queued) return undefined;
    const t = setTimeout(reload, 1500);
    return () => clearTimeout(t);
  }, [job, reload]);
  return (
    <Modal title={`Batch #${id}: e-mail delivery`} onClose={onClose}>
      {!job ? <Spinner /> : <DeliverySummary job={job} onChange={setData} />}
    </Modal>
  );
}

/** What an approver sees: who submitted the batch, its options, and every row that will be issued. */
function ApprovalReview({ id, onClose, onDone }) {
  const ws = useWorkspace();
  const { user } = useAuth();
  const { data } = useLoad(() => ws.api.jobRows(id), [id]);
  const [busy, setBusy] = useState(false);
  const own = data && Number(data.job.createdBy) === Number(user?.id);
  const decide = async (approve) => {
    const note = approve
      ? true
      : await confirmDialog({ title: `Reject batch #${id}`, message: 'Nothing will be issued. The person who submitted it is told why.',
        confirmText: 'Reject batch', danger: true, prompt: true, placeholder: 'Reason' });
    if (!note) return;
    setBusy(true);
    try {
      if (approve) await ws.api.approveJob(id); else await ws.api.rejectJob(id, note);
      toast.success(approve ? 'Approved: issuing now' : 'Rejected');
      onDone();
    } catch (e) { toast.error(errorText(e)); } finally { setBusy(false); }
  };
  return (
    <Modal title={`Review batch #${id}`} wide onClose={onClose} actions={data && can(ws, 'APPROVE') && <>
      <button type="button" className="btn danger" disabled={busy} onClick={() => decide(false)}><X size={14} /> Reject</button>
      <button type="button" className="btn primary" disabled={busy || own} title={own ? 'You submitted this batch; another owner must approve it.' : ''}
        onClick={() => decide(true)}><Check size={14} /> Approve and issue {data.rows.length}</button></>}>
      {!data ? <Spinner /> : (
        <div className="stack">
          <p className="small">Submitted by <b>{data.job.createdByName || 'API key'}</b> {fmtDate(data.job.createdAt)} · {data.job.templateName} v{data.job.versionNo}
            {' · '}{data.job.validityMonths ? `valid ${data.job.validityMonths} months` : 'no expiry'}{data.job.sendEmail ? ' · e-mailed to recipients' : ''}</p>
          {own && <div className="alert warn small">You submitted this batch, so another owner has to approve it. You can still reject (withdraw) it.</div>}
          <div className="table-scroll" style={{ maxHeight: 420 }}>
            <table className="table small">
              <thead><tr><th>#</th>{data.fields.map((f) => <th key={f.key}>{f.label || f.key}</th>)}</tr></thead>
              <tbody>{data.rows.map((r) => (
                <tr key={r.rowIndex}><td>{r.rowIndex + 1}</td>{data.fields.map((f) => {
                  const v = r.values[f.key];
                  return <td key={f.key}>{String(v ?? '').startsWith('asset:') ? '(image)' : String(v ?? '')}</td>;
                })}</tr>))}</tbody>
            </table>
          </div>
        </div>
      )}
    </Modal>
  );
}
