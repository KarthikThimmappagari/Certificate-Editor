import { useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import toast from 'react-hot-toast';
import { Archive, CopyPlus, FilePlus2, LayoutTemplate, Pencil, Plus } from 'lucide-react';
import { useWorkspace, can } from '../workspace.jsx';
import { Empty, Modal, PageHead, Spinner, confirmDialog, errorText, fmtDate, useLoad } from '../components/ui.jsx';

const CATEGORY = { participation: 'Participation', achievement: 'Achievement', completion: 'Course completion', bonafide: 'Bonafide',
  study: 'Study', transfer: 'Transfer', other: 'Other' };

function Status({ t }) {
  if (!t.publishedVersion) return <span className="badge draft">draft · never published</span>;
  return (
    <>
      <span className="badge live">live v{t.publishedVersion}</span>
      {t.hasUnpublishedChanges && <span className="badge draft">unpublished changes</span>}
    </>
  );
}

export default function TemplateList() {
  const ws = useWorkspace();
  const navigate = useNavigate();
  const editable = can(ws, 'DESIGN');
  const { data, loading, error, reload } = useLoad(() => ws.api.templates(), [ws.id]);
  const [gallery, setGallery] = useState(false);

  const duplicate = async (t) => {
    try {
      const c = await ws.api.createTemplate({ duplicateOf: t.id });
      toast.success('Duplicated');
      navigate(`/w/${ws.id}/templates/${c.id}`);
    } catch (e) { toast.error(errorText(e)); }
  };
  const archive = async (t) => {
    if (!await confirmDialog({ title: 'Archive template', message: `Archive "${t.name}"? Certificates already issued from it stay valid and downloadable.`, confirmText: 'Archive', danger: true })) return;
    try { await ws.api.archive(t.id); reload(); } catch (e) { toast.error(errorText(e)); }
  };

  return (
    <div className="page">
      <PageHead title="Templates" sub="Design a certificate, test it with sample data, then publish it for issuing.">
        {editable && <button type="button" className="btn primary" onClick={() => setGallery(true)}><Plus size={16} /> New template</button>}
      </PageHead>
      {loading && !data && <Spinner label="Loading…" />}
      {error && <div className="alert error">{errorText(error)}</div>}
      {data && !data.length && (
        <Empty icon={LayoutTemplate} title="No templates yet">
          {editable ? <>Start from a ready-made design or a blank page.<div style={{ marginTop: 12 }}>
            <button type="button" className="btn primary" onClick={() => setGallery(true)}><Plus size={16} /> New template</button></div></>
            : 'An editor or owner can create templates.'}
        </Empty>
      )}
      {data && data.length > 0 && (
        <table className="table">
          <thead><tr><th>Name</th><th>Type</th><th>Status</th><th>Draft saved</th><th /></tr></thead>
          <tbody>
            {data.map((t) => (
              <tr key={t.id}>
                <td><Link to={`/w/${ws.id}/templates/${t.id}`}><b>{t.name}</b></Link>{t.description && <div className="muted small">{t.description}</div>}</td>
                <td>{CATEGORY[t.category] || t.category}</td>
                <td><Status t={t} /></td>
                <td className="small muted">{fmtDate(t.draftUpdatedAt)}</td>
                <td className="row-actions" style={{ justifyContent: 'flex-end' }}>
                  <Link className="btn small" to={`/w/${ws.id}/templates/${t.id}`}><Pencil size={13} /> {editable ? 'Edit' : 'View'}</Link>
                  {editable && <button type="button" className="icon-btn" title="Duplicate" onClick={() => duplicate(t)}><CopyPlus size={15} /></button>}
                  {editable && <button type="button" className="icon-btn danger" title="Archive" onClick={() => archive(t)}><Archive size={15} /></button>}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      {gallery && <StarterGallery onClose={() => setGallery(false)} />}
    </div>
  );
}

function StarterGallery({ onClose }) {
  const ws = useWorkspace();
  const navigate = useNavigate();
  const { data } = useLoad(() => ws.api.starters(), [ws.id]);
  const [busy, setBusy] = useState(null);
  const create = async (starter) => {
    setBusy(starter.key);
    try {
      const t = await ws.api.createTemplate({ starter: starter.key });
      navigate(`/w/${ws.id}/templates/${t.id}`);
    } catch (e) { toast.error(errorText(e)); setBusy(null); }
  };
  return (
    <Modal title="Start a new template" onClose={onClose} wide>
      {!data ? <Spinner label="Loading…" /> : (
        <div className="starter-grid">
          {data.map((s) => (
            <button type="button" key={s.key} className="starter" disabled={!!busy} onClick={() => create(s)}>
              <span className={`starter-thumb cat-${s.category}`}>{s.key === 'blank' ? <FilePlus2 size={26} /> : <LayoutTemplate size={26} />}</span>
              <b>{s.name}</b>
              <span className="muted small">{s.description}</span>
              <span className="small">{busy === s.key ? 'Creating…' : `${s.fieldCount} field${s.fieldCount === 1 ? '' : 's'}`}</span>
            </button>
          ))}
        </div>
      )}
    </Modal>
  );
}
