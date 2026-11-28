import { useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router-dom';
import toast from 'react-hot-toast';
import { Archive, ArrowLeft, CheckCircle2, Download, ExternalLink, Pencil, Upload } from 'lucide-react';
import { useWorkspace, can } from '../workspace.jsx';
import { Modal, Spinner, StatusBadge, errorText, fmtDate, useLoad } from '../components/ui.jsx';
import { DeliveryList, SendDocumentForm, SharePanel } from '../components/Sharing.jsx';
import References from '../components/References.jsx';
import PdfTools from '../components/PdfTools.jsx';
import { UploadDocument } from './Library.jsx';

/** One library document: details, versions, approval, PDF tools, references and sharing. */
export default function DocumentPage() {
  const ws = useWorkspace();
  const { docId } = useParams();
  const navigate = useNavigate();
  const { data: d, setData, reload } = useLoad(() => ws.api.document(docId), [docId]);
  const { data: deliveries, reload: reloadDeliveries } = useLoad(() => ws.api.documentDeliveries(docId), [docId]);
  const [edit, setEdit] = useState(null);
  const [newVersion, setNewVersion] = useState(false);
  if (!d) return <div className="page"><Spinner /></div>;
  const editable = can(ws, 'EDIT');
  const run = async (fn, ok) => { try { setData(await fn()); if (ok) toast.success(ok); } catch (e) { toast.error(errorText(e)); } };
  const archived = d.status === 'ARCHIVED';

  return (
    <div className="page">
      <Link className="small" to={`/w/${ws.id}/library`}><ArrowLeft size={13} /> Library</Link>
      <div className="page-head">
        <div>
          <h1>{d.title} <span className="muted small">v{d.versionNo}</span></h1>
          <p className="muted"><StatusBadge status={d.status} /> {d.category} · {d.pageCount} page{d.pageCount === 1 ? '' : 's'} · {(d.sizeBytes / 1024).toFixed(0)} KB
            {d.kind !== 'UPLOAD' && <> · {d.kind === 'EXPORT' ? 'exported from a brochure' : 'created with PDF tools'}</>}
            {d.source && <> from <Link to={`/w/${ws.id}/documents/${d.source.id}`}>{d.source.title} v{d.source.versionNo}</Link></>}</p>
          {d.operation && d.kind !== 'UPLOAD' && <p className="muted small">{d.operation}</p>}
          {d.description && <p>{d.description}</p>}
        </div>
        <div className="row-actions">
          <a className="btn" href={ws.api.documentFileUrl(d.id)}><Download size={14} /> Download</a>
          <a className="btn" href={ws.api.documentFileUrl(d.id, true)} target="_blank" rel="noreferrer"><ExternalLink size={14} /> Open</a>
          {can(ws, 'PUBLISH') && d.status !== 'APPROVED' && !archived &&
            <button type="button" className="btn primary" onClick={() => run(() => ws.api.approveDocument(d.id), 'Approved: this is now the version staff find')}>
              <CheckCircle2 size={14} /> Approve this version</button>}
          {editable && <button type="button" className="btn" onClick={() => setEdit({ title: d.title, category: d.category, tags: d.tags || '', description: d.description || '' })}><Pencil size={14} /> Details</button>}
          {editable && <button type="button" className="btn" onClick={() => setNewVersion(true)}><Upload size={14} /> New version</button>}
          {editable && <button type="button" className="btn ghost" onClick={() => run(() => ws.api.archiveDocument(d.id, !archived), archived ? 'Restored' : 'Archived')}>
            <Archive size={14} /> {archived ? 'Restore' : 'Archive'}</button>}
        </div>
      </div>

      <div className="doc-grid">
        <section className="card">
          <PdfTools doc={d} onSaved={(nd) => navigate(`/w/${ws.id}/documents/${nd.id}`)} />
        </section>
        <aside className="stack">
          <section className="card">
            <h4 style={{ marginTop: 0 }}>Versions</h4>
            <table className="table small"><tbody>{d.versions.map((v) => (
              <tr key={v.id} className={String(v.id) === String(d.id) ? 'selected' : ''}>
                <td><Link to={`/w/${ws.id}/documents/${v.id}`}>v{v.versionNo}</Link></td>
                <td><StatusBadge status={v.status} /></td>
                <td className="muted">{v.createdByName} {fmtDate(v.createdAt)}</td></tr>))}</tbody></table>
            <p className="muted small">Approving a version supersedes the previously approved one. Files are never changed: edits and tools always save a new document.</p>
          </section>
          <section className="card"><References ownerType="DOCUMENT" ownerId={d.id} /></section>
          <section className="card">
            <SharePanel targetType="DOCUMENT" targetId={d.id} unavailable={archived} />
            {!archived && <SendDocumentForm documentId={d.id} onSent={reloadDeliveries} />}
            <DeliveryList deliveries={deliveries} onChanged={reloadDeliveries} />
          </section>
        </aside>
      </div>

      {edit && (
        <Modal title="Document details" onClose={() => setEdit(null)} actions={<>
          <button type="button" className="btn ghost" onClick={() => setEdit(null)}>Cancel</button>
          <button type="button" className="btn primary" onClick={async () => { await run(() => ws.api.updateDocument(d.id, edit), 'Saved'); setEdit(null); }}>Save</button></>}>
          <div className="stack">
            <label className="field"><span className="field-label">Title</span><input value={edit.title} onChange={(e) => setEdit({ ...edit, title: e.target.value })} /></label>
            <label className="field"><span className="field-label">Category</span><input value={edit.category} onChange={(e) => setEdit({ ...edit, category: e.target.value })} /></label>
            <label className="field"><span className="field-label">Tags</span><input value={edit.tags} onChange={(e) => setEdit({ ...edit, tags: e.target.value })} /></label>
            <label className="field"><span className="field-label">Description</span><textarea rows={3} value={edit.description} onChange={(e) => setEdit({ ...edit, description: e.target.value })} /></label>
          </div>
        </Modal>)}
      {newVersion && <UploadDocument categories={[]} newVersionOf={d.id} onClose={() => setNewVersion(false)}
        onDone={(nd) => { setNewVersion(false); navigate(`/w/${ws.id}/documents/${nd.id}`); reload(); }} />}
    </div>
  );
}
