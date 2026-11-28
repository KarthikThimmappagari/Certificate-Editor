import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router-dom';
import toast from 'react-hot-toast';
import {
  ArrowLeft, Code, Eye, FileDown, History as HistoryIcon, LayoutPanelLeft, Plus, Redo2, Rocket, Save, Trash2, Undo2, Upload,
} from 'lucide-react';
import { useWorkspace, can } from '../workspace.jsx';
import { openBlob } from '../api.js';
import { Modal, Spinner, confirmDialog, errorText, fmtDate } from '../components/ui.jsx';
import DataForm, { sampleValues } from '../components/DataForm.jsx';
import { BLOCK_TYPES, newBlock, newPage, PAGE_SIZES, withPages } from '../designer/blocks.js';
import { cloneBlock, findBlock, insertAfter, insertIntoColumn, moveBefore, moveBlock, removeBlock, updateBlock } from '../designer/tree.js';
import BlockList from '../designer/BlockList.jsx';
import PropertyPanel from '../designer/PropertyPanel.jsx';
import PageThemePanel from '../designer/PageThemePanel.jsx';
import Preview from '../designer/Preview.jsx';
import FieldsEditor, { referencedKeys } from '../designer/FieldsEditor.jsx';
import Palette from '../designer/Palette.jsx';
import { InsertTarget } from '../designer/fields.jsx';

const HISTORY_LIMIT = 100;

export default function Designer() {
  const { id } = useParams();
  const ws = useWorkspace();
  const navigate = useNavigate();
  const editable = can(ws, 'EDIT');
  const canPublish = can(ws, 'PUBLISH');
  const insertTarget = useRef(null);

  const [meta, setMeta] = useState(null); // server state: revision, published version, problems
  const [doc, setDocState] = useState(null); // { name, mode, design, html, css, page, fields }
  const [testValues, setTestValues] = useState({});
  const [dirty, setDirty] = useState(false);
  const [saving, setSaving] = useState(false);
  const [assets, setAssets] = useState([]);
  const [leftTab, setLeftTab] = useState('blocks');
  const [rightTab, setRightTab] = useState('block');
  const [centerTab, setCenterTab] = useState('preview');
  const [pageIdx, setPageIdx] = useState(0);
  const [selectedId, setSelectedId] = useState(null);
  const [preview, setPreview] = useState({ html: '', loading: false, error: '' });
  const [showVersions, setShowVersions] = useState(false);
  const [showPublish, setShowPublish] = useState(false);
  const undo = useRef([]);
  const redo = useRef([]);
  const lastPush = useRef(0);

  const loadAssets = useCallback(() => ws.api.assets().then(setAssets).catch(() => setAssets([])), [ws.api]);

  const apply = useCallback((t) => {
    setMeta({ revision: t.revision, publishedVersion: t.publishedVersion, publishedAt: t.publishedAt,
      hasUnpublishedChanges: t.hasUnpublishedChanges, problems: t.problems || [], draftUpdatedAt: t.draftUpdatedAt, category: t.category,
      docType: t.docType, categories: t.categories,
      description: t.description });
  }, []);

  const load = useCallback(async () => {
    try {
      const t = await ws.api.template(id);
      apply(t);
      setDocState({ name: t.name, mode: t.editorMode, design: t.design ? withPages(t.design) : null, html: t.html || '', css: t.css || '',
        page: t.page || { size: 'A4', orientation: 'LANDSCAPE', margin: '10' }, fields: t.fields || [] });
      setTestValues(t.testData || {});
      setDirty(false);
      undo.current = []; redo.current = [];
    } catch (e) {
      toast.error(errorText(e));
      navigate(`/w/${ws.id}/templates`);
    }
  }, [ws.api, ws.id, id, apply, navigate]);
  useEffect(() => { load(); loadAssets(); }, [load, loadAssets]);

  // Every edit goes through setDoc so undo/redo see it. Rapid typing is grouped into one step.
  const setDoc = useCallback((fn) => {
    setDocState((prev) => {
      const next = typeof fn === 'function' ? fn(prev) : fn;
      if (prev && next !== prev) {
        const now = Date.now();
        if (now - lastPush.current > 600) undo.current = [...undo.current.slice(-HISTORY_LIMIT + 1), prev];
        lastPush.current = now;
        redo.current = [];
      }
      return next;
    });
    setDirty(true);
  }, []);
  const doUndo = () => {
    if (!undo.current.length) return;
    setDocState((cur) => { redo.current = [...redo.current, cur]; return undo.current.pop(); });
    lastPush.current = 0;
    setDirty(true);
  };
  const doRedo = () => {
    if (!redo.current.length) return;
    setDocState((cur) => { undo.current = [...undo.current, cur]; return redo.current.pop(); });
    lastPush.current = 0;
    setDirty(true);
  };

  const design = doc?.design;
  const pages = design?.pages || [];
  const page = pages[Math.min(pageIdx, Math.max(0, pages.length - 1))];
  const blocks = page?.blocks || [];
  const selected = selectedId ? findBlock(blocks, selectedId) : null;
  const setDesign = (fn) => setDoc((d) => ({ ...d, design: fn(d.design) }));
  const setBlocks = (fn) => setDesign((dz) => ({ ...dz, pages: dz.pages.map((p, i) => (i === pageIdx ? { ...p, blocks: fn(p.blocks || []) } : p)) }));
  const setPage = (patch) => setDesign((dz) => ({ ...dz, pages: dz.pages.map((p, i) => (i === pageIdx ? { ...p, ...patch } : p)) }));

  const used = useMemo(() => (doc ? referencedKeys(doc.mode === 'HTML' ? doc.html : JSON.stringify(doc.design || {})) : new Set()), [doc]);

  // ------------------------------------------------------------------ preview
  const payload = useMemo(() => doc && ({
    editorMode: doc.mode, design: doc.design, html: doc.html, css: doc.css, page: doc.page, fields: doc.fields, values: testValues,
  }), [doc, testValues]);
  const seq = useRef(0);
  useEffect(() => {
    if (!payload || !editable) return undefined;
    const t = setTimeout(async () => {
      const n = ++seq.current;
      setPreview((p) => ({ ...p, loading: true }));
      try {
        const html = await ws.api.previewHtml(id, payload);
        if (n === seq.current) setPreview({ html, loading: false, error: '' });
      } catch (e) {
        if (n === seq.current) setPreview((p) => ({ ...p, loading: false, error: errorText(e) }));
      }
    }, 450);
    return () => clearTimeout(t);
  }, [payload, ws.api, id, editable]);

  const previewPdf = async () => {
    try { openBlob(await ws.api.previewPdf(id, payload)); } catch (e) { toast.error(errorText(e)); }
  };

  // ------------------------------------------------------------------ save / publish
  const save = async () => {
    if (!editable || saving || !doc) return null;
    setSaving(true);
    try {
      const t = await ws.api.saveTemplate(id, {
        name: doc.name, category: meta.category, description: meta.description, editorMode: doc.mode, design: doc.design,
        html: doc.html, css: doc.css, page: doc.page, fields: doc.fields, testData: testValues, revision: meta.revision,
      });
      apply(t);
      setDirty(false);
      if (t.problems?.length) toast(`Draft saved. Fix ${t.problems.length > 1 ? 'these problems' : 'this problem'} before publishing.`, { icon: '⚠️' });
      else toast.success('Draft saved. The published version is unchanged.');
      return t;
    } catch (e) {
      toast.error(errorText(e), { duration: 7000 });
      return null;
    } finally { setSaving(false); }
  };

  useEffect(() => {
    const onKey = (e) => {
      const mod = e.ctrlKey || e.metaKey;
      if (mod && e.key.toLowerCase() === 's') { e.preventDefault(); save(); }
      if (mod && e.key.toLowerCase() === 'z' && !e.target.closest?.('input,textarea')) { e.preventDefault(); if (e.shiftKey) doRedo(); else doUndo(); }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  });
  useEffect(() => {
    const warn = (e) => { if (dirty) { e.preventDefault(); e.returnValue = ''; } };
    window.addEventListener('beforeunload', warn);
    return () => window.removeEventListener('beforeunload', warn);
  }, [dirty]);

  const back = async () => {
    if (dirty && !await confirmDialog({ title: 'Unsaved changes', message: 'Leave without saving the draft?', confirmText: 'Discard changes', danger: true })) return;
    navigate(`/w/${ws.id}/${meta?.docType === 'BROCHURE' ? 'brochures' : 'templates'}`);
  };

  // ------------------------------------------------------------------ mode
  const toHtml = async () => {
    if (!await confirmDialog({ title: 'Switch to HTML mode', message: 'Edit this template as HTML and CSS (advanced). The current design is converted; you can switch back to the visual designer, but HTML edits are not carried back.', confirmText: 'Convert to HTML' })) return;
    try {
      const c = await ws.api.compile(id, doc.design);
      setDoc((d) => ({ ...d, mode: 'HTML', html: c.html, css: c.css, page: c.page }));
      setCenterTab('html');
    } catch (e) { toast.error(errorText(e)); }
  };
  const toDesigner = async () => {
    if (!doc.design) return toast.error('This template has no visual design to return to.');
    if (!await confirmDialog({ title: 'Back to the visual designer', message: 'Your HTML and CSS changes will not be used. Continue?', confirmText: 'Use the visual design', danger: true })) return;
    setDoc((d) => ({ ...d, mode: 'DESIGNER' }));
    setCenterTab('preview');
  };

  if (!doc || !meta) return <div className="center pad"><Spinner label="Loading template…" /></div>;
  const html = doc.mode === 'HTML';
  const status = !meta.publishedVersion ? <span className="badge draft">never published</span>
    : <><span className="badge live">live v{meta.publishedVersion}</span>{(meta.hasUnpublishedChanges || dirty) && <span className="badge draft">draft differs</span>}</>;

  return (
    <InsertTarget.Provider value={insertTarget}>
      <div className="designer">
        <div className="designer-bar">
          <button type="button" className="btn ghost small" onClick={back}><ArrowLeft size={14} /> Templates</button>
          <input className="title-input" aria-label="Template name" value={doc.name} disabled={!editable} onChange={(e) => setDoc((d) => ({ ...d, name: e.target.value }))} />
          {status}
          {dirty && <span className="muted small">unsaved</span>}
          <div className="spacer" />
          {editable && <>
            <button type="button" className="icon-btn" title="Undo (Ctrl+Z)" disabled={!undo.current.length} onClick={doUndo}><Undo2 size={16} /></button>
            <button type="button" className="icon-btn" title="Redo (Ctrl+Shift+Z)" disabled={!redo.current.length} onClick={doRedo}><Redo2 size={16} /></button>
            <button type="button" className="btn small" onClick={html ? toDesigner : toHtml}>
              {html ? <><LayoutPanelLeft size={14} /> Visual designer</> : <><Code size={14} /> HTML mode</>}</button>
            <button type="button" className="btn small" onClick={previewPdf}><FileDown size={14} /> Preview PDF</button>
          </>}
          <button type="button" className="btn small" onClick={() => setShowVersions(true)}><HistoryIcon size={14} /> Versions</button>
          {editable && <>
            <button type="button" className="btn small" disabled={saving || !dirty} onClick={save}><Save size={14} /> {saving ? 'Saving…' : 'Save draft'}</button>
            {canPublish && <button type="button" className="btn small primary" onClick={() => setShowPublish(true)}><Rocket size={14} /> Publish</button>}
          </>}
        </div>
        {meta.problems?.length > 0 && !dirty && (
          <div className="banner"><b>Before publishing:</b> {meta.problems.slice(0, 4).join(' · ')}</div>
        )}
        {!editable && <div className="banner">You can view this template. Editors and owners can change it.</div>}

        <div className="designer-body" style={{ gridTemplateColumns: '310px minmax(360px, 1fr) 370px' }}>
          {/* ------------------------------------------------------------ left */}
          <div className="pane left">
            <div className="tabs">
              {!html && <button type="button" className={leftTab === 'blocks' ? 'active' : ''} onClick={() => setLeftTab('blocks')}>Blocks</button>}
              <button type="button" className={leftTab === 'fields' || (html && leftTab === 'blocks') ? 'active' : ''} onClick={() => setLeftTab('fields')}>Fields ({doc.fields.length})</button>
              <button type="button" className={leftTab === 'test' ? 'active' : ''} onClick={() => setLeftTab('test')}>Test data</button>
              <button type="button" className={leftTab === 'images' ? 'active' : ''} onClick={() => setLeftTab('images')}>Images</button>
            </div>
            {leftTab === 'blocks' && !html && (
              <fieldset className="plain" disabled={!editable}>
                <PagesBar pages={pages} pageIdx={pageIdx} setPageIdx={(i) => { setPageIdx(i); setSelectedId(null); }} page={page} setPage={setPage}
                  addPage={() => { setDesign((dz) => ({ ...dz, pages: [...dz.pages, newPage(`Page ${dz.pages.length + 1}`)] })); setPageIdx(pages.length); }}
                  deletePage={async () => {
                    if (pages.length < 2) return;
                    if (!await confirmDialog({ title: 'Delete page', message: `Delete "${page.name}" and its blocks?`, confirmText: 'Delete', danger: true })) return;
                    setDesign((dz) => ({ ...dz, pages: dz.pages.filter((_, i) => i !== pageIdx) }));
                    setPageIdx(Math.max(0, pageIdx - 1));
                  }} />
                <h4>Add a block</h4>
                <div className="add-grid">
                  {Object.entries(BLOCK_TYPES).map(([type, def]) => {
                    const Icon = def.icon;
                    return (
                      <button type="button" key={type} className="add-btn" title={def.hint} onClick={() => {
                        const b = newBlock(type);
                        setBlocks((bl) => insertAfter(bl, selectedId, b));
                        setSelectedId(b.id);
                        setRightTab('block');
                      }}><Icon size={14} /> {def.label}</button>
                    );
                  })}
                </div>
                <h4>On this page</h4>
                {blocks.length ? (
                  <BlockList blocks={blocks} selectedId={selectedId} onSelect={(bid) => { setSelectedId(bid); setRightTab('block'); }}
                    onMove={(bid, d) => setBlocks((bl) => moveBlock(bl, bid, d))}
                    onMoveBefore={(bid, target) => setBlocks((bl) => moveBefore(bl, bid, target))}
                    onToggle={(bid) => setBlocks((bl) => updateBlock(bl, bid, (b) => ({ ...b, hidden: !b.hidden })))}
                    onDuplicate={(bid) => setBlocks((bl) => insertAfter(bl, bid, cloneBlock(findBlock(bl, bid))))}
                    onDelete={(bid) => { setBlocks((bl) => removeBlock(bl, bid)); if (bid === selectedId) setSelectedId(null); }} />
                ) : <p className="muted small">This page is empty. Add a block above.</p>}
              </fieldset>
            )}
            {(leftTab === 'fields' || (html && leftTab === 'blocks')) && (
              <FieldsEditor fields={doc.fields} used={used} disabled={!editable} onChange={(fields) => setDoc((d) => ({ ...d, fields }))} />
            )}
            {leftTab === 'test' && (
              <div className="stack">
                <p className="muted small">Test data is only for previews here. It is saved with the draft and never issued or added to recipients.</p>
                <div className="row-actions">
                  <button type="button" className="btn small" onClick={() => setTestValues(sampleValues(doc.fields, 'sample', testValues))}>Fill blanks</button>
                  <button type="button" className="btn small" onClick={() => setTestValues(sampleValues(doc.fields, 'long'))}>Long values</button>
                  <button type="button" className="btn small" onClick={() => setTestValues(sampleValues(doc.fields, 'blank-optional', testValues))}>Blank optional</button>
                </div>
                <DataForm fields={doc.fields} values={testValues} api={ws.api} assets={assets} disabled={!editable}
                  onChange={(v) => { setTestValues(v); setDirty(true); }} />
              </div>
            )}
            {leftTab === 'images' && <ImageLibrary assets={assets} reload={loadAssets} editable={editable} />}
          </div>

          {/* ------------------------------------------------------------ center */}
          <div className="pane center">
            {html && (
              <div className="tabs center-tabs">
                {['preview', 'html', 'css'].map((t) => <button type="button" key={t} className={centerTab === t ? 'active' : ''} onClick={() => setCenterTab(t)}>{t.toUpperCase()}</button>)}
              </div>
            )}
            {(!html || centerTab === 'preview') && (editable
              ? <Preview html={preview.html} loading={preview.loading} error={preview.error} />
              : <div className="pad muted">Live preview is available to editors. Issuers can preview the published version on the Issue page.</div>)}
            {html && centerTab === 'html' && (
              <textarea className="code-area mono" spellCheck={false} value={doc.html} disabled={!editable}
                onChange={(e) => setDoc((d) => ({ ...d, html: e.target.value }))} />
            )}
            {html && centerTab === 'css' && (
              <textarea className="code-area mono" spellCheck={false} value={doc.css} disabled={!editable}
                onChange={(e) => setDoc((d) => ({ ...d, css: e.target.value }))} />
            )}
          </div>

          {/* ------------------------------------------------------------ right */}
          <div className="pane right">
            <div className="tabs">
              {!html && <button type="button" className={rightTab === 'block' ? 'active' : ''} onClick={() => setRightTab('block')}>Block</button>}
              <button type="button" className={rightTab === 'page' || (html && rightTab === 'block') ? 'active' : ''} onClick={() => setRightTab('page')}>Page &amp; theme</button>
              <button type="button" className={rightTab === 'insert' ? 'active' : ''} onClick={() => setRightTab('insert')}>Insert</button>
            </div>
            <fieldset className="plain" disabled={!editable}>
              {rightTab === 'block' && !html && (
                <PropertyPanel block={selected} assets={assets}
                  onChange={(b) => setBlocks((bl) => updateBlock(bl, b.id, () => b))}
                  onAddToColumn={(colsId, i, b) => { setBlocks((bl) => insertIntoColumn(bl, colsId, i, b)); setSelectedId(b.id); }} />
              )}
              {(rightTab === 'page' || (html && rightTab === 'block')) && (html
                ? <HtmlPageSettings page={doc.page} onChange={(p) => setDoc((d) => ({ ...d, page: p }))} />
                : <PageThemePanel design={design} assets={assets} onChange={(dz) => setDesign(() => dz)} />)}
              {rightTab === 'insert' && <Palette fields={doc.fields} />}
            </fieldset>
          </div>
        </div>
      </div>
      {showVersions && <Versions id={id} onClose={() => setShowVersions(false)} editable={editable}
        onRestored={(t) => { apply(t); load(); setShowVersions(false); }} />}
      {showPublish && <PublishDialog dirty={dirty} problems={meta.problems} save={save} id={id} onClose={() => setShowPublish(false)}
        onPublished={(t) => { apply(t); setShowPublish(false); }} />}
    </InsertTarget.Provider>
  );
}

function PagesBar({ pages, pageIdx, setPageIdx, page, setPage, addPage, deletePage }) {
  return (
    <>
      <div className="outline-head"><h4>Pages</h4></div>
      <div className="page-tabs">
        {pages.map((p, i) => <button type="button" key={p.id} className={`page-tab${i === pageIdx ? ' active' : ''}`} onClick={() => setPageIdx(i)}>{p.name || `Page ${i + 1}`}</button>)}
        <button type="button" className="page-tab add" onClick={addPage}><Plus size={12} /> Page</button>
      </div>
      {page && (
        <div className="page-settings">
          <input aria-label="Page name" value={page.name || ''} onChange={(e) => setPage({ name: e.target.value })} />
          <div className="page-actions">
            <button type="button" className="icon-btn danger" title="Delete page" disabled={pages.length < 2} onClick={deletePage}><Trash2 size={13} /></button>
          </div>
          <input className="page-showif mono" aria-label="Print only when" placeholder="Print only when this field has a value (optional)"
            value={page.showIf || ''} onChange={(e) => setPage({ showIf: e.target.value.trim() })} />
        </div>
      )}
    </>
  );
}

function HtmlPageSettings({ page, onChange }) {
  const p = page || {};
  return (
    <div className="props">
      <h3>Page</h3>
      <section className="form-grid">
        <label className="field wide"><span className="field-label">Size</span>
          <select value={p.size || 'A4'} onChange={(e) => onChange({ ...p, size: e.target.value })}>
            {PAGE_SIZES.map((s) => <option key={s.value} value={s.value}>{s.label}</option>)}</select></label>
        <label className="field"><span className="field-label">Orientation</span>
          <select value={p.orientation || 'PORTRAIT'} onChange={(e) => onChange({ ...p, orientation: e.target.value })}>
            <option>PORTRAIT</option><option>LANDSCAPE</option></select></label>
        <label className="field"><span className="field-label">Margins (mm: top right bottom left)</span>
          <input className="mono" value={p.margin || '10'} onChange={(e) => onChange({ ...p, margin: e.target.value })} /></label>
      </section>
      <h4>Notes</h4>
      <p className="muted small">Use <code>{'{{field}}'}</code> placeholders and helpers such as <code>{'{{formatDate date "d MMMM yyyy"}}'}</code>.
        Separate pages with <code>{'<div class="crs-break"></div>'}</code> at the top level. Lay out with tables and blocks: the PDF engine
        supports CSS 2.1 (no flexbox or grid). Scripts and event handlers are removed from the output.</p>
    </div>
  );
}

function ImageLibrary({ assets, reload, editable }) {
  const ws = useWorkspace();
  const [name, setName] = useState('');
  const [busy, setBusy] = useState(false);
  const upload = async (e) => {
    const file = e.target.files?.[0];
    e.target.value = '';
    if (!file) return;
    setBusy(true);
    try {
      const n = name.trim() || file.name.replace(/\.[^.]+$/, '').replace(/[^A-Za-z0-9_-]/g, '_').slice(0, 60);
      await ws.api.uploadAsset(file, n);
      setName('');
      reload();
      toast.success(`Uploaded "${n}". Use it in Image, Signature, Background or {{img:${n}}}.`);
    } catch (err) { toast.error(errorText(err)); } finally { setBusy(false); }
  };
  return (
    <div className="stack">
      <p className="muted small">Logos, signatures, seals and backgrounds shared by this workspace's templates. PNG, JPEG or GIF up to 3 MB.</p>
      {editable && (
        <div className="row-actions">
          <input placeholder="Name (e.g. principal_signature)" value={name} onChange={(e) => setName(e.target.value)} style={{ flex: 1 }} />
          <label className="btn small"><Upload size={12} /> {busy ? 'Uploading…' : 'Upload'}
            <input type="file" accept="image/png,image/jpeg,image/gif" hidden onChange={upload} /></label>
        </div>
      )}
      <div className="asset-grid">
        {assets.map((a) => (
          <div className="asset" key={a.id}>
            <img src={ws.api.assetUrl(a.id)} alt={a.name} />
            <code className="small">{a.name}</code>
          </div>
        ))}
        {!assets.length && <p className="muted small">No images yet.</p>}
      </div>
    </div>
  );
}

function Versions({ id, onClose, onRestored, editable }) {
  const ws = useWorkspace();
  const [list, setList] = useState(null);
  useEffect(() => { ws.api.versions(id).then(setList).catch((e) => toast.error(errorText(e))); }, [ws.api, id]);
  const restore = async (v) => {
    if (!await confirmDialog({ title: `Restore version ${v.versionNo}`, message: `Replace the current draft with version ${v.versionNo}? The live version does not change until you publish.`, confirmText: 'Restore to draft' })) return;
    try { onRestored(await ws.api.restore(id, v.versionNo)); toast.success(`Draft now matches v${v.versionNo}`); } catch (e) { toast.error(errorText(e)); }
  };
  return (
    <Modal title="Published versions" onClose={onClose}>
      {!list ? <Spinner /> : !list.length ? <p className="muted">Nothing published yet. Certificates can be issued once you publish.</p> : (
        <table className="table">
          <thead><tr><th>Version</th><th>Published</th><th>Note</th><th /></tr></thead>
          <tbody>{list.map((v) => (
            <tr key={v.id}>
              <td><b>v{v.versionNo}</b> {v.current && <span className="badge live">live</span>}</td>
              <td className="small">{fmtDate(v.publishedAt)}<div className="muted">{v.publishedByName}</div></td>
              <td className="small">{v.note}</td>
              <td>{editable && <button type="button" className="btn small" onClick={() => restore(v)}>Restore to draft</button>}</td>
            </tr>
          ))}</tbody>
        </table>
      )}
    </Modal>
  );
}

function PublishDialog({ dirty, problems, save, id, onClose, onPublished }) {
  const ws = useWorkspace();
  const [note, setNote] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const publish = async () => {
    setBusy(true); setError('');
    try {
      if (dirty && !await save()) { setBusy(false); return; }
      const t = await ws.api.publish(id, note);
      toast.success(`Published v${t.publishedVersion}. New certificates use this version.`);
      onPublished(t);
    } catch (e) { setError(errorText(e)); } finally { setBusy(false); }
  };
  return (
    <Modal title="Publish template" onClose={onClose} actions={<>
      <button type="button" className="btn ghost" onClick={onClose}>Cancel</button>
      <button type="button" className="btn primary" disabled={busy} onClick={publish}><Rocket size={14} /> {busy ? 'Publishing…' : dirty ? 'Save and publish' : 'Publish'}</button>
    </>}>
      <p>Publishing freezes the current draft as a new version. Certificates issued from now on use it; certificates already issued keep the version they were issued with. Later draft edits stay private until you publish again.</p>
      {!dirty && problems?.length > 0 && <div className="alert warn small">{problems.join(' ')}</div>}
      <label className="field"><span className="field-label">What changed? (optional)</span>
        <input value={note} maxLength={300} onChange={(e) => setNote(e.target.value)} placeholder="e.g. New signature for the director" /></label>
      {error && <div className="alert error">{error}</div>}
      <p className="muted small"><Eye size={12} /> Tip: check the PDF preview with long names and blank optional fields first (Test data tab).</p>
    </Modal>
  );
}
