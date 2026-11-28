import { useState } from 'react';
import { Link } from 'react-router-dom';
import toast from 'react-hot-toast';
import { ExternalLink, FileText, Lock, Plus, Trash2 } from 'lucide-react';
import { useWorkspace, can } from '../workspace.jsx';
import { errorText, useLoad } from './ui.jsx';

/**
 * "Online references" for a template/brochure or document: web addresses, or private library
 * documents. Library documents still open only for people allowed to see them; recipients of a
 * shared copy see them as internal.
 */
export default function References({ ownerType, ownerId }) {
  const ws = useWorkspace();
  const { data: links, reload } = useLoad(() => ws.api.links(ownerType, ownerId), [ownerType, ownerId]);
  const [form, setForm] = useState(null);
  const [docs, setDocs] = useState([]);
  const editable = can(ws, 'EDIT');
  const start = async () => {
    setForm({ kind: 'url', label: '', url: '', documentId: '' });
    try { setDocs(await ws.api.documents({ status: 'APPROVED' })); } catch { /* list stays empty */ }
  };
  const add = async () => {
    try {
      await ws.api.addLink({ ownerType, ownerId, label: form.label, url: form.kind === 'url' ? form.url : null,
        documentId: form.kind === 'doc' && form.documentId ? Number(form.documentId) : null });
      setForm(null); reload();
    } catch (e) { toast.error(errorText(e)); }
  };
  const remove = async (id) => { try { await ws.api.removeLink(id); reload(); } catch (e) { toast.error(errorText(e)); } };
  return (
    <div className="stack">
      <h4 style={{ margin: '8px 0 0' }}>References</h4>
      <p className="muted small">Links shown with this item and on its shared copies. Library documents stay private: only workspace members can open them.</p>
      {(links || []).map((l) => (
        <div key={l.id} className="row-actions small">
          {l.url ? <a href={l.url} target="_blank" rel="noopener noreferrer"><ExternalLink size={12} /> {l.label}</a>
            : <Link to={`/w/${ws.id}/documents/${l.documentId}`}><FileText size={12} /> {l.label}</Link>}
          {!l.url && <span className="muted"><Lock size={11} /> {l.documentTitle}{l.documentStatus && l.documentStatus !== 'APPROVED' ? ` (${l.documentStatus.toLowerCase()})` : ''}</span>}
          {editable && <button type="button" className="icon-btn danger" title="Remove" onClick={() => remove(l.id)}><Trash2 size={13} /></button>}
        </div>))}
      {editable && !form && <div><button type="button" className="btn small" onClick={start}><Plus size={13} /> Add reference</button></div>}
      {form && (
        <div className="form-grid">
          <label className="field"><span className="field-label">Label</span><input value={form.label} onChange={(e) => setForm({ ...form, label: e.target.value })} /></label>
          <label className="field"><span className="field-label">Links to</span>
            <select value={form.kind} onChange={(e) => setForm({ ...form, kind: e.target.value })}>
              <option value="url">A web address</option><option value="doc">A library document</option></select></label>
          {form.kind === 'url'
            ? <label className="field" style={{ gridColumn: '1/-1' }}><span className="field-label">Address</span>
              <input placeholder="https://" value={form.url} onChange={(e) => setForm({ ...form, url: e.target.value })} /></label>
            : <label className="field" style={{ gridColumn: '1/-1' }}><span className="field-label">Approved document</span>
              <select value={form.documentId} onChange={(e) => setForm({ ...form, documentId: e.target.value })}>
                <option value="">Choose…</option>{docs.map((d) => <option key={d.id} value={d.id}>{d.title} (v{d.versionNo})</option>)}</select></label>}
          <div className="row-actions"><button type="button" className="btn small primary" onClick={add}>Add</button>
            <button type="button" className="btn small ghost" onClick={() => setForm(null)}>Cancel</button></div>
        </div>)}
    </div>
  );
}
