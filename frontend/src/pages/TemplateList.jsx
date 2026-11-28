import { useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import toast from 'react-hot-toast';
import { Archive, CopyPlus, FileDown, FilePlus2, LayoutTemplate, Link2, Newspaper, Pencil, Plus } from 'lucide-react';
import { useWorkspace, can } from '../workspace.jsx';
import { Empty, Modal, PageHead, Spinner, confirmDialog, errorText, fmtDate, useLoad } from '../components/ui.jsx';
import References from '../components/References.jsx';

const CATEGORY = { participation: 'Participation', achievement: 'Achievement', completion: 'Course completion', bonafide: 'Bonafide',
  study: 'Study', transfer: 'Transfer', other: 'Other', flyer: 'Flyer', profile: 'Company profile', handout: 'Handout', event: 'Event material' };

function Status({ t }) {
  if (!t.publishedVersion) return <span className="badge draft">draft · never published</span>;
  return (
    <>
      <span className="badge live">live v{t.publishedVersion}</span>
      {t.hasUnpublishedChanges && <span className="badge draft">unpublished changes</span>}
    </>
  );
}

export default function TemplateList({ docType = 'CERTIFICATE' }) {
  const ws = useWorkspace();
  const navigate = useNavigate();
  const editable = can(ws, 'EDIT');
  const brochure = docType === 'BROCHURE';
  const { data, loading, error, reload } = useLoad(() => ws.api.templates(docType), [ws.id, docType]);
  const [gallery, setGallery] = useState(false);
  const [refs, setRefs] = useState(null);
  const [exporting, setExporting] = useState(null);
  const exportPdf = async (t) => {
    setExporting(t.id);
    try {
      const d = await ws.api.exportTemplate(t.id);
      toast.success(`Exported "${d.title}" to the library. Share it from there.`);
      navigate(`/w/${ws.id}/documents/${d.id}`);
    } catch (e) { toast.error(errorText(e)); } finally { setExporting(null); }
  };
  const Icon = brochure ? Newspaper : LayoutTemplate;
  const noun = brochure ? 'brochure' : 'template';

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
      <PageHead title={brochure ? 'Brochures' : 'Certificate templates'}
        sub={brochure ? 'Flyers, company profiles, handouts and event material in your brand. Publish a version, export it as a PDF, then share it from the library.'
          : 'Design a certificate, test it with sample data, then publish it for issuing.'}>
        {editable && <button type="button" className="btn primary" onClick={() => setGallery(true)}><Plus size={16} /> New {noun}</button>}
      </PageHead>
      {loading && !data && <Spinner label="Loading…" />}
      {error && <div className="alert error">{errorText(error)}</div>}
      {data && !data.length && (
        <Empty icon={Icon} title={`No ${noun}s yet`}>
          {editable ? <>Start from a ready-made design or a blank page.<div style={{ marginTop: 12 }}>
            <button type="button" className="btn primary" onClick={() => setGallery(true)}><Plus size={16} /> New {noun}</button></div></>
            : `An editor or owner can create ${noun}s.`}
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
                  {brochure && t.publishedVersion && (can(ws, 'EDIT') || can(ws, 'SHARE')) &&
                    <button type="button" className="btn small" disabled={exporting === t.id} onClick={() => exportPdf(t)}><FileDown size={13} /> {exporting === t.id ? 'Exporting…' : `Export v${t.publishedVersion} as PDF`}</button>}
                  <button type="button" className="icon-btn" title="References (links and library documents)" onClick={() => setRefs(t)}><Link2 size={15} /></button>
                  {editable && <button type="button" className="icon-btn" title="Duplicate" onClick={() => duplicate(t)}><CopyPlus size={15} /></button>}
                  {editable && <button type="button" className="icon-btn danger" title="Archive" onClick={() => archive(t)}><Archive size={15} /></button>}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      {gallery && <StarterGallery docType={docType} onClose={() => setGallery(false)} />}
      {refs && <Modal title={`References: ${refs.name}`} onClose={() => setRefs(null)}><References ownerType="TEMPLATE" ownerId={refs.id} /></Modal>}
      {brochure && <p className="muted small" style={{ marginTop: 16 }}>Exports are PDFs rendered from the published version (page size and margins as designed),
        saved in the library with a link back to that version. Editing a brochure never changes its starter or earlier exports.</p>}
    </div>
  );
}

function StarterGallery({ onClose, docType }) {
  const ws = useWorkspace();
  const navigate = useNavigate();
  const { data } = useLoad(() => ws.api.starters(docType), [ws.id, docType]);
  const [busy, setBusy] = useState(null);
  const create = async (starter) => {
    setBusy(starter.key);
    try {
      const t = await ws.api.createTemplate({ starter: starter.key, docType });
      navigate(`/w/${ws.id}/templates/${t.id}`);
    } catch (e) { toast.error(errorText(e)); setBusy(null); }
  };
  return (
    <Modal title={docType === 'BROCHURE' ? 'Start a new brochure' : 'Start a new template'} onClose={onClose} wide>
      {!data ? <Spinner label="Loading…" /> : (
        <div className="starter-grid">
          {data.map((s) => (
            <button type="button" key={s.key} className="starter" disabled={!!busy} onClick={() => create(s)}>
              <span className={`starter-thumb cat-${s.category}`}>{s.key === 'blank' ? <FilePlus2 size={26} /> : <LayoutTemplate size={26} />}</span>
              <b>{s.name}</b>
              <span className="muted small">{s.description}</span>
              <span className="small">{busy === s.key ? 'Creating…' : docType === 'BROCHURE' ? 'Editable copy' : `${s.fieldCount} field${s.fieldCount === 1 ? '' : 's'}`}</span>
            </button>
          ))}
        </div>
      )}
    </Modal>
  );
}
