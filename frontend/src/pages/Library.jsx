import { useEffect, useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import toast from 'react-hot-toast';
import { BookOpen, FileText, LayoutTemplate, Newspaper, Search, Upload } from 'lucide-react';
import { useWorkspace, can } from '../workspace.jsx';
import { Empty, Modal, PageHead, Spinner, errorText, fmtDate } from '../components/ui.jsx';

const TYPES = [['', 'Everything'], ['certificate', 'Certificate templates'], ['brochure', 'Brochures'], ['document', 'Documents (PDF)']];
const ICON = { certificate: LayoutTemplate, brochure: Newspaper, document: FileText };
const LABEL = { certificate: 'Certificate template', brochure: 'Brochure', document: 'PDF' };

/** The company library: one place to find the approved version of templates, brochures and reference PDFs. */
export default function Library() {
  const ws = useWorkspace();
  const navigate = useNavigate();
  const [f, setF] = useState({ q: '', type: '', category: '', approved: true });
  const [data, setData] = useState(null);
  const [upload, setUpload] = useState(false);
  useEffect(() => {
    const t = setTimeout(() => ws.api.library(f).then(setData).catch((e) => toast.error(errorText(e))), 200);
    return () => clearTimeout(t);
  }, [f, ws.api]);
  const set = (k, v) => setF({ ...f, [k]: v });
  const open = (i) => navigate(i.itemType === 'document' ? `/w/${ws.id}/documents/${i.id}` : `/w/${ws.id}/templates/${i.id}`);

  return (
    <div className="page">
      <PageHead title="Library" sub="Approved templates, brochures, policies, training material and reference PDFs. Staff see the approved version by default.">
        {can(ws, 'EDIT') && <button type="button" className="btn primary" onClick={() => setUpload(true)}><Upload size={15} /> Upload PDF</button>}
      </PageHead>
      <div className="filters">
        <div className="search"><Search size={14} /><input placeholder="Search titles, descriptions and tags" value={f.q} onChange={(e) => set('q', e.target.value)} /></div>
        <select value={f.type} onChange={(e) => set('type', e.target.value)} aria-label="Type">{TYPES.map(([v, l]) => <option key={v} value={v}>{l}</option>)}</select>
        <select value={f.category} onChange={(e) => set('category', e.target.value)} aria-label="Category">
          <option value="">Any category</option>{(data?.categories || []).map((c) => <option key={c} value={c}>{c}</option>)}</select>
        <label className="toggle" style={{ gridColumn: 'auto' }}><input type="checkbox" checked={f.approved} onChange={(e) => set('approved', e.target.checked)} /> Approved only</label>
      </div>
      {!data ? <Spinner /> : !data.items.length ? (
        <Empty icon={BookOpen} title={f.approved ? 'Nothing approved matches' : 'Nothing matches'}>
          {f.approved ? 'Untick "Approved only" to include drafts.' : 'Upload a PDF, or publish a template or brochure.'}</Empty>
      ) : (
        <table className="table">
          <thead><tr><th>Title</th><th>Type</th><th>Category</th><th>Status</th><th>Updated</th></tr></thead>
          <tbody>{data.items.map((i) => {
            const Icon = ICON[i.itemType] || FileText;
            return (
              <tr key={`${i.itemType}-${i.id}`} className="clickable" onClick={() => open(i)}>
                <td><Icon size={14} className="muted" /> <b>{i.title}</b>{i.description && <div className="muted small">{i.description}</div>}
                  {i.tags && <div className="small">{i.tags.split(', ').map((t) => <span key={t} className="chip">{t}</span>)}</div>}</td>
                <td className="small">{LABEL[i.itemType]}{i.pageCount ? ` · ${i.pageCount} p.` : ''}</td>
                <td className="small">{i.category}</td>
                <td><span className={`badge ${i.status === 'APPROVED' ? 'live' : i.status === 'DRAFT' ? 'draft' : ''}`}>
                  {i.status === 'APPROVED' ? (i.itemType === 'document' ? 'approved' : 'published') : i.status.toLowerCase()}</span>
                  {i.version ? <span className="muted small"> v{i.version}</span> : null}</td>
                <td className="small">{fmtDate(i.updatedAt)}</td>
              </tr>
            );
          })}</tbody>
        </table>
      )}
      {upload && <UploadDocument categories={data?.categories || []} onClose={() => setUpload(false)} onDone={(d) => navigate(`/w/${ws.id}/documents/${d.id}`)} />}
      <p className="muted small" style={{ marginTop: 16 }}>Certificate templates and brochures appear here once published; open <Link to={`/w/${ws.id}/templates`}>templates</Link> or{' '}
        <Link to={`/w/${ws.id}/brochures`}>brochures</Link> to edit drafts.</p>
    </div>
  );
}

/** Upload a PDF (or a new version of one) with its library details. */
export function UploadDocument({ categories, onClose, onDone, newVersionOf }) {
  const ws = useWorkspace();
  const [file, setFile] = useState(null);
  const [meta, setMeta] = useState({ title: '', category: 'reference', tags: '', description: '' });
  const [busy, setBusy] = useState(false);
  const submit = async () => {
    setBusy(true);
    try {
      const extra = newVersionOf ? { newVersionOf } : { ...meta };
      const d = await ws.api.uploadDocument(file, extra);
      toast.success(newVersionOf ? `Version ${d.versionNo} uploaded` : 'Uploaded');
      onDone(d);
    } catch (e) { toast.error(errorText(e), { duration: 7000 }); } finally { setBusy(false); }
  };
  return (
    <Modal title={newVersionOf ? 'Upload a new version' : 'Upload a PDF'} onClose={onClose} actions={<>
      <button type="button" className="btn ghost" onClick={onClose}>Cancel</button>
      <button type="button" className="btn primary" disabled={!file || busy} onClick={submit}>{busy ? 'Checking…' : 'Upload'}</button></>}>
      <div className="stack">
        <input type="file" accept="application/pdf,.pdf" onChange={(e) => setFile(e.target.files?.[0] || null)} />
        {!newVersionOf && <>
          <label className="field"><span className="field-label">Title</span>
            <input value={meta.title} placeholder={file ? file.name.replace(/\.pdf$/i, '') : ''} onChange={(e) => setMeta({ ...meta, title: e.target.value })} /></label>
          <label className="field"><span className="field-label">Category</span>
            <select value={meta.category} onChange={(e) => setMeta({ ...meta, category: e.target.value })}>{categories.map((c) => <option key={c}>{c}</option>)}</select></label>
          <label className="field"><span className="field-label">Tags (comma separated)</span><input value={meta.tags} onChange={(e) => setMeta({ ...meta, tags: e.target.value })} /></label>
          <label className="field"><span className="field-label">Description</span>
            <textarea rows={2} value={meta.description} onChange={(e) => setMeta({ ...meta, description: e.target.value })} /></label>
        </>}
        <p className="muted small">PDF only, checked on the server (size, page limit, damaged or password-protected files are refused).
          {newVersionOf ? ' It keeps this document\'s details and starts as a draft until approved.' : ' New uploads start as drafts; approve one to show it in the library.'}</p>
      </div>
    </Modal>
  );
}
