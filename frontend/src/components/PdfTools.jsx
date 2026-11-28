import { useEffect, useMemo, useState } from 'react';
import toast from 'react-hot-toast';
import { ArrowLeft, ArrowRight, Download, Eye, EyeOff, Layers, RotateCcw, RotateCw, Save, Scissors, Undo2 } from 'lucide-react';
import { useWorkspace, can } from '../workspace.jsx';
import { errorText, useLoad } from './ui.jsx';

const initial = (n) => Array.from({ length: n }, (_, i) => ({ page: i + 1, rotate: 0, keep: true }));

/**
 * Page tools for a library document. Everything here builds a request; the server does the work
 * on a copy and saves a new document (or returns a download), so the original never changes.
 */
export default function PdfTools({ doc, onSaved }) {
  const ws = useWorkspace();
  const editable = can(ws, 'EDIT');
  const [pages, setPages] = useState(() => initial(doc.pageCount));
  const [wm, setWm] = useState({ text: '', opacity: 0.15 });
  const [overlays, setOverlays] = useState([]);
  const [title, setTitle] = useState('');
  const [busy, setBusy] = useState(false);
  const [ranges, setRanges] = useState('');
  const [mergeWith, setMergeWith] = useState([]);
  const { data: assets } = useLoad(() => ws.api.assets(), [ws.id]);
  const { data: others } = useLoad(() => ws.api.documents(), [ws.id]);
  useEffect(() => { setPages(initial(doc.pageCount)); setWm({ text: '', opacity: 0.15 }); setOverlays([]); setTitle(''); }, [doc.id, doc.pageCount]);

  const kept = pages.filter((p) => p.keep);
  const changed = useMemo(() => pages.some((p, i) => !p.keep || p.rotate || p.page !== i + 1), [pages]);
  const move = (i, d) => {
    const j = i + d;
    if (j < 0 || j >= pages.length) return;
    const next = [...pages];
    [next[i], next[j]] = [next[j], next[i]];
    setPages(next);
  };
  const update = (i, patch) => setPages(pages.map((p, j) => (j === i ? { ...p, ...patch } : p)));

  const body = () => ({
    pages: changed ? kept.map((p) => ({ page: p.page, rotate: p.rotate })) : null,
    watermark: wm.text.trim() ? { text: wm.text.trim(), opacity: Number(wm.opacity) } : null,
    overlays: overlays.length ? overlays.map((o) => ({ ...o, assetId: o.assetId ? Number(o.assetId) : null })) : null,
    title: title || null,
  });
  const nothing = !changed && !wm.text.trim() && !overlays.length;

  const save = async (asNewVersion) => {
    if (!kept.length) return toast.error('Keep at least one page.');
    setBusy(true);
    try {
      const d = await ws.api.transform(doc.id, { ...body(), save: true, asNewVersion });
      toast.success(asNewVersion ? `Saved as version ${d.versionNo}` : `Saved "${d.title}". The original is unchanged.`);
      onSaved(d);
    } catch (e) { toast.error(errorText(e), { duration: 7000 }); } finally { setBusy(false); }
  };
  const download = async () => {
    setBusy(true);
    try {
      const blob = await ws.api.transformPdf(doc.id, body());
      const a = document.createElement('a');
      a.href = URL.createObjectURL(blob);
      a.download = `${doc.title} (edited).pdf`;
      a.click();
      setTimeout(() => URL.revokeObjectURL(a.href), 30_000);
    } catch (e) { toast.error(errorText(e), { duration: 7000 }); } finally { setBusy(false); }
  };
  const split = async () => {
    const list = ranges.split(/[;\s]+|,(?=\s*\d+\s*-)/).map((r) => r.trim()).filter(Boolean);
    setBusy(true);
    try { const parts = await ws.api.split(doc.id, { ranges: list }); toast.success(`Created ${parts.length} documents`); onSaved(parts[0]); }
    catch (e) { toast.error(errorText(e)); } finally { setBusy(false); }
  };
  const merge = async () => {
    setBusy(true);
    try {
      const d = await ws.api.merge({ documentIds: [doc.id, ...mergeWith.map(Number)], title: title || null, save: true });
      toast.success(`Merged into "${d.title}"`); onSaved(d);
    } catch (e) { toast.error(errorText(e)); } finally { setBusy(false); }
  };

  return (
    <div className="stack">
      <div className="row-actions">
        <h3 style={{ margin: 0 }}>Pages</h3>
        <span className="muted small">{kept.length} of {pages.length} kept{changed ? ' · changed' : ''}</span>
        <div className="spacer" />
        {changed && <button type="button" className="btn small ghost" onClick={() => setPages(initial(doc.pageCount))}><Undo2 size={13} /> Reset</button>}
      </div>
      <div className="page-grid">
        {pages.map((p, i) => (
          <div key={p.page} className={`page-tile${p.keep ? '' : ' removed'}`}>
            <div className="page-thumb">
              <img src={ws.api.pageImageUrl(doc.id, p.page)} alt={`Page ${p.page}`} loading="lazy" style={{ transform: `rotate(${p.rotate}deg)` }} />
            </div>
            <div className="page-tile-bar">
              <span className="small">p. {p.page}</span>
              {editable && <>
                <button type="button" className="icon-btn" title="Move left" disabled={i === 0} onClick={() => move(i, -1)}><ArrowLeft size={13} /></button>
                <button type="button" className="icon-btn" title="Move right" disabled={i === pages.length - 1} onClick={() => move(i, 1)}><ArrowRight size={13} /></button>
                <button type="button" className="icon-btn" title="Rotate left" onClick={() => update(i, { rotate: (p.rotate + 270) % 360 })}><RotateCcw size={13} /></button>
                <button type="button" className="icon-btn" title="Rotate right" onClick={() => update(i, { rotate: (p.rotate + 90) % 360 })}><RotateCw size={13} /></button>
                <button type="button" className="icon-btn" title={p.keep ? 'Remove page' : 'Keep page'} onClick={() => update(i, { keep: !p.keep })}>
                  {p.keep ? <EyeOff size={13} /> : <Eye size={13} />}</button>
              </>}
            </div>
          </div>))}
      </div>

      {editable && <>
        <p className="muted small">To extract pages, remove the ones you do not need (or use Split below). Overlays and watermarks are drawn on top of the page;
          they do not remove anything underneath, so they are not redaction.</p>
        <div className="form-grid">
          <label className="field"><span className="field-label">Watermark text</span>
            <input value={wm.text} maxLength={60} placeholder="e.g. DRAFT or INTERNAL" onChange={(e) => setWm({ ...wm, text: e.target.value })} /></label>
          <label className="field"><span className="field-label">Watermark opacity</span>
            <input type="range" min="0.05" max="0.6" step="0.05" value={wm.opacity} onChange={(e) => setWm({ ...wm, opacity: e.target.value })} /></label>
        </div>
        <div className="stack">
          {overlays.map((o, i) => (
            <div key={i} className="form-grid overlay-row">
              <label className="field"><span className="field-label">{o.type === 'text' ? 'Text' : 'Image'}</span>
                {o.type === 'text'
                  ? <input value={o.text} maxLength={200} onChange={(e) => setOverlays(overlays.map((x, j) => (j === i ? { ...x, text: e.target.value } : x)))} />
                  : <select value={o.assetId || ''} onChange={(e) => setOverlays(overlays.map((x, j) => (j === i ? { ...x, assetId: e.target.value } : x)))}>
                    <option value="">Choose an image…</option>{(assets || []).map((a) => <option key={a.id} value={a.id}>{a.name}</option>)}</select>}</label>
              <label className="field"><span className="field-label">Pages</span>
                <input value={o.pages} placeholder="all, first, last or 1,3-4" onChange={(e) => setOverlays(overlays.map((x, j) => (j === i ? { ...x, pages: e.target.value } : x)))} /></label>
              <label className="field"><span className="field-label">From left (mm)</span>
                <input type="number" value={o.xMm} onChange={(e) => setOverlays(overlays.map((x, j) => (j === i ? { ...x, xMm: Number(e.target.value) } : x)))} /></label>
              <label className="field"><span className="field-label">From top (mm)</span>
                <input type="number" value={o.yMm} onChange={(e) => setOverlays(overlays.map((x, j) => (j === i ? { ...x, yMm: Number(e.target.value) } : x)))} /></label>
              <label className="field"><span className="field-label">{o.type === 'text' ? 'Size (pt)' : 'Width (mm)'}</span>
                <input type="number" value={o.type === 'text' ? o.size : o.widthMm}
                  onChange={(e) => setOverlays(overlays.map((x, j) => (j === i ? { ...x, [o.type === 'text' ? 'size' : 'widthMm']: Number(e.target.value) } : x)))} /></label>
              <button type="button" className="btn small ghost" onClick={() => setOverlays(overlays.filter((_, j) => j !== i))}>Remove</button>
            </div>))}
          <div className="row-actions">
            <button type="button" className="btn small" onClick={() => setOverlays([...overlays, { type: 'text', text: '', pages: 'all', xMm: 10, yMm: 10, size: 10 }])}>Add text overlay</button>
            <button type="button" className="btn small" onClick={() => setOverlays([...overlays, { type: 'image', assetId: '', pages: 'first', xMm: 10, yMm: 10, widthMm: 30 }])}>Add image overlay</button>
          </div>
        </div>
        <div className="row-actions">
          <input placeholder={`Title for the new document (default: ${doc.title} (edited))`} value={title} onChange={(e) => setTitle(e.target.value)} style={{ maxWidth: 340 }} />
          <button type="button" className="btn primary" disabled={busy || nothing} onClick={() => save(false)}><Save size={14} /> Save as new document</button>
          <button type="button" className="btn" disabled={busy || nothing} onClick={() => save(true)}><Layers size={14} /> Save as new version</button>
          <button type="button" className="btn" disabled={busy || nothing} onClick={download}><Download size={14} /> Download only</button>
        </div>

        <div className="form-grid">
          <label className="field"><span className="field-label">Split into documents by page range</span>
            <input value={ranges} placeholder="e.g. 1-3; 4; 5-10" onChange={(e) => setRanges(e.target.value)} /></label>
          <div className="row-actions" style={{ alignItems: 'end' }}><button type="button" className="btn" disabled={busy || !ranges.trim()} onClick={split}><Scissors size={14} /> Split</button></div>
          <label className="field"><span className="field-label">Merge: append these documents after this one (in order)</span>
            <select multiple value={mergeWith} onChange={(e) => setMergeWith([...e.target.selectedOptions].map((o) => o.value))} style={{ minHeight: 80 }}>
              {(others || []).filter((o) => o.id !== doc.id).map((o) => <option key={o.id} value={o.id}>{o.title} v{o.versionNo} ({o.pageCount} p.)</option>)}</select></label>
          <div className="row-actions" style={{ alignItems: 'end' }}><button type="button" className="btn" disabled={busy || !mergeWith.length} onClick={merge}><Layers size={14} /> Merge and save</button></div>
        </div>
      </>}
    </div>
  );
}
