import { useEffect, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import toast from 'react-hot-toast';
import { Ban, Download, ExternalLink, FileText, Search } from 'lucide-react';
import { useWorkspace, can } from '../workspace.jsx';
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
  const [filters, setFilters] = useState({ q: '', templateId: '', status: '', from: '', to: '' });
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
          <option value="">Any status</option><option value="ISSUED">Issued</option><option value="REVOKED">Revoked</option></select>
        <input type="date" aria-label="From" value={filters.from} onChange={(e) => set('from', e.target.value)} style={{ width: 'auto' }} />
        <input type="date" aria-label="To" value={filters.to} onChange={(e) => set('to', e.target.value)} style={{ width: 'auto' }} />
        {jobId && <span className="chip">Batch #{jobId} <button type="button" className="icon-btn" onClick={() => { params.delete('job'); setParams(params); }}>×</button></span>}
        {jobId && <a className="btn small" href={ws.api.jobZipUrl(jobId)}><Download size={13} /> ZIP</a>}
      </div>
      {!data ? <Spinner /> : !data.items.length ? <Empty icon={FileText} title="No certificates found" /> : (
        <>
          <table className="table">
            <thead><tr><th>Number</th><th>Recipient</th><th>Template</th><th>Issued</th><th>Status</th><th /></tr></thead>
            <tbody>{data.items.map((c) => (
              <tr key={c.id} className="clickable" onClick={() => setOpen(c.id)}>
                <td className="mono"><b>{c.certificateNo}</b></td>
                <td>{c.recipientName}<div className="muted small">{c.recipientEmail}</div></td>
                <td>{c.templateName} <span className="muted small">v{c.versionNo}</span></td>
                <td className="small">{fmtDate(c.issuedAt)}</td>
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
          {c.status === 'REVOKED' && <div className="alert error">Revoked {fmtDate(c.revokedAt)}: {c.revokeReason}</div>}
          <dl className="kv">{Object.entries(c.values || {}).map(([k, v]) => <span key={k} style={{ display: 'contents' }}><dt>{k}</dt><dd>{String(v).startsWith('asset:') ? '(image)' : String(v) || '—'}</dd></span>)}</dl>
          <p className="muted small mono">PDF SHA-256 {c.pdfSha256}</p>
          <div className="row-actions">
            <a className="btn primary" href={ws.api.certificatePdfUrl(c.id)}><Download size={14} /> Download original PDF</a>
            <a className="btn" href={ws.api.certificatePdfUrl(c.id, true)} target="_blank" rel="noreferrer"><ExternalLink size={14} /> Open</a>
            {c.verifyUrl && <a className="btn" href={c.verifyUrl} target="_blank" rel="noreferrer">Verification page</a>}
            <div className="spacer" />
            {can(ws, 'REVOKE') && c.status === 'ISSUED' && <button type="button" className="btn danger" onClick={revoke}><Ban size={14} /> Revoke</button>}
          </div>
        </div>
      )}
    </Modal>
  );
}

function Batches({ onOpen }) {
  const ws = useWorkspace();
  const { data, reload } = useLoad(() => ws.api.jobs(), [ws.id]);
  useEffect(() => {
    if (!data?.some((j) => !j.status.startsWith('COMPLETED'))) return undefined;
    const t = setTimeout(reload, 1500);
    return () => clearTimeout(t);
  }, [data, reload]);
  if (!data) return <Spinner />;
  if (!data.length) return <Empty icon={FileText} title="No batches yet">Batches you issue from a file appear here.</Empty>;
  return (
    <table className="table">
      <thead><tr><th>Batch</th><th>Template</th><th>Progress</th><th>Status</th><th>Started</th><th /></tr></thead>
      <tbody>{data.map((j) => (
        <tr key={j.id}>
          <td>#{j.id} <span className="muted small">{j.createdVia === 'API' ? 'via API' : ''}</span></td>
          <td>{j.templateName} <span className="muted small">v{j.versionNo}</span></td>
          <td className="small">{j.succeeded}/{j.total} issued{j.failed ? `, ${j.failed} failed` : ''}</td>
          <td><StatusBadge status={j.status} /></td>
          <td className="small">{fmtDate(j.createdAt)}</td>
          <td className="nowrap">
            <button type="button" className="btn small" onClick={() => onOpen(j.id)}>Certificates</button>
            {j.succeeded > 0 && <a className="icon-btn" title="Download ZIP" href={ws.api.jobZipUrl(j.id)}><Download size={15} /></a>}
          </td>
        </tr>))}</tbody>
    </table>
  );
}
