import { useEffect, useState } from 'react';
import toast from 'react-hot-toast';
import { Pencil, Plus, Search, Trash2, Upload, Users } from 'lucide-react';
import { useWorkspace, can } from '../workspace.jsx';
import { Empty, Modal, PageHead, Spinner, confirmDialog, errorText, fmtDate } from '../components/ui.jsx';

const PAGE = 50;

/** Saved recipients (kept apart from template test data). Their data pre-fills issue forms by field key. */
export default function Recipients() {
  const ws = useWorkspace();
  const editable = can(ws, 'ISSUE');
  const [q, setQ] = useState('');
  const [page, setPage] = useState(0);
  const [data, setData] = useState(null);
  const [editing, setEditing] = useState(null);
  const [importing, setImporting] = useState(false);
  const load = () => ws.api.recipients({ q, page, size: PAGE }).then(setData).catch((e) => toast.error(errorText(e)));
  useEffect(() => { const t = setTimeout(load, 200); return () => clearTimeout(t); }, [q, page, ws.id]); // eslint-disable-line react-hooks/exhaustive-deps

  const remove = async (r) => {
    if (!await confirmDialog({ title: 'Delete recipient', message: `Delete ${r.name}? Certificates already issued to them are kept.`, confirmText: 'Delete', danger: true })) return;
    try { await ws.api.deleteRecipient(r.id); load(); } catch (e) { toast.error(errorText(e)); }
  };

  return (
    <div className="page">
      <PageHead title="Recipients" sub="People you issue certificates to. Saved details fill in matching template fields when issuing.">
        {editable && <>
          <a className="btn" href="/samples/recipients-sample.csv" download><Upload size={14} style={{ transform: 'rotate(180deg)' }} /> Sample file</a>
          <button type="button" className="btn" onClick={() => setImporting(true)}><Upload size={14} /> Import CSV / XLSX</button>
          <button type="button" className="btn primary" onClick={() => setEditing({})}><Plus size={14} /> Add recipient</button>
        </>}
      </PageHead>
      <div className="filters"><div className="search"><Search size={14} /><input placeholder="Search name, e-mail or reference" value={q}
        onChange={(e) => { setQ(e.target.value); setPage(0); }} /></div></div>
      {!data ? <Spinner /> : !data.items.length ? (
        <Empty icon={Users} title={q ? 'No matches' : 'No saved recipients yet'}>{!q && 'Add people one by one or import a spreadsheet. You can also issue without saving recipients.'}</Empty>
      ) : (
        <>
          <table className="table">
            <thead><tr><th>Name</th><th>E-mail</th><th>Reference</th><th>Saved details</th><th>Updated</th><th /></tr></thead>
            <tbody>{data.items.map((r) => (
              <tr key={r.id}>
                <td><b>{r.name}</b></td><td>{r.email}</td><td className="mono small">{r.externalRef}</td>
                <td className="small muted">{Object.entries(r.data || {}).slice(0, 3).map(([k, v]) => `${k}: ${v}`).join(' · ')}</td>
                <td className="small muted">{fmtDate(r.updatedAt)}</td>
                <td className="nowrap">{editable && <>
                  <button type="button" className="icon-btn" title="Edit" onClick={() => setEditing(r)}><Pencil size={14} /></button>
                  <button type="button" className="icon-btn danger" title="Delete" onClick={() => remove(r)}><Trash2 size={14} /></button></>}</td>
              </tr>))}</tbody>
          </table>
          <div className="pager">
            <span className="muted small">{data.total} recipient(s)</span>
            <button type="button" className="btn small" disabled={page === 0} onClick={() => setPage(page - 1)}>Previous</button>
            <button type="button" className="btn small" disabled={(page + 1) * PAGE >= data.total} onClick={() => setPage(page + 1)}>Next</button>
          </div>
        </>
      )}
      {editing && <RecipientForm initial={editing} onClose={() => setEditing(null)} onSaved={() => { setEditing(null); load(); }} />}
      {importing && <ImportDialog onClose={() => setImporting(false)} onDone={() => { setImporting(false); load(); }} />}
    </div>
  );
}

function RecipientForm({ initial, onClose, onSaved }) {
  const ws = useWorkspace();
  const [r, setR] = useState({ name: initial.name || '', email: initial.email || '', externalRef: initial.externalRef || '',
    data: Object.entries(initial.data || {}).map(([k, v]) => ({ k, v })) });
  const [errors, setErrors] = useState({});
  const [busy, setBusy] = useState(false);
  const save = async () => {
    setBusy(true); setErrors({});
    const body = { name: r.name, email: r.email, externalRef: r.externalRef, data: Object.fromEntries(r.data.filter((x) => x.k.trim()).map((x) => [x.k.trim(), x.v])) };
    try {
      if (initial.id) await ws.api.updateRecipient(initial.id, body); else await ws.api.createRecipient(body);
      toast.success('Saved');
      onSaved();
    } catch (e) { setErrors(e.details || {}); toast.error(errorText(e)); } finally { setBusy(false); }
  };
  return (
    <Modal title={initial.id ? 'Edit recipient' : 'Add recipient'} onClose={onClose} actions={<>
      <button type="button" className="btn ghost" onClick={onClose}>Cancel</button>
      <button type="button" className="btn primary" disabled={busy} onClick={save}>Save</button></>}>
      <div className="form-grid">
        <label className={`field wide${errors.name ? ' has-error' : ''}`}><span className="field-label">Name *</span>
          <input value={r.name} onChange={(e) => setR({ ...r, name: e.target.value })} />{errors.name && <span className="field-error">{errors.name}</span>}</label>
        <label className={`field${errors.email ? ' has-error' : ''}`}><span className="field-label">E-mail</span>
          <input type="email" value={r.email} onChange={(e) => setR({ ...r, email: e.target.value })} />{errors.email && <span className="field-error">{errors.email}</span>}</label>
        <label className="field"><span className="field-label">Reference (e.g. student or employee ID)</span>
          <input value={r.externalRef} onChange={(e) => setR({ ...r, externalRef: e.target.value })} /></label>
      </div>
      <h4>Saved details</h4>
      <p className="muted small">Keys that match a template field key (e.g. <code>className</code>) fill that field when issuing.</p>
      {r.data.map((x, i) => (
        <div className="pair" key={i} style={{ marginBottom: 6 }}>
          <input className="mono" placeholder="key" value={x.k} onChange={(e) => setR({ ...r, data: r.data.map((y, j) => (j === i ? { ...y, k: e.target.value } : y)) })} />
          <div className="row-actions" style={{ flexWrap: 'nowrap' }}>
            <input placeholder="value" value={x.v} onChange={(e) => setR({ ...r, data: r.data.map((y, j) => (j === i ? { ...y, v: e.target.value } : y)) })} />
            <button type="button" className="icon-btn danger" onClick={() => setR({ ...r, data: r.data.filter((_, j) => j !== i) })}><Trash2 size={13} /></button>
          </div>
        </div>
      ))}
      <button type="button" className="btn small" onClick={() => setR({ ...r, data: [...r.data, { k: '', v: '' }] })}><Plus size={12} /> Add detail</button>
      {errors.data && <div className="field-error">{errors.data}</div>}
    </Modal>
  );
}

const camel = (h) => {
  const w = String(h).replace(/[^A-Za-z0-9 ]/g, ' ').trim().split(/\s+/).filter(Boolean);
  const k = w.map((x, i) => (i ? x[0].toUpperCase() + x.slice(1) : x[0].toLowerCase() + x.slice(1))).join('');
  return /^[A-Za-z]/.test(k) ? k.slice(0, 40) : '';
};

function ImportDialog({ onClose, onDone }) {
  const ws = useWorkspace();
  const [file, setFile] = useState(null);
  const [map, setMap] = useState({ name: '', email: '', externalRef: '' });
  const [errors, setErrors] = useState(null);
  const [busy, setBusy] = useState(false);
  const pick = async (e) => {
    const f = e.target.files?.[0];
    e.target.value = '';
    if (!f) return;
    try {
      const p = await ws.api.parseFile(f);
      const find = (...names) => p.headers.find((h) => names.includes(h.toLowerCase().replace(/[^a-z]/g, ''))) || '';
      setMap({ name: find('name', 'recipientname', 'fullname', 'studentname'), email: find('email', 'emailaddress', 'recipientemail'),
        externalRef: find('externalref', 'reference', 'id', 'studentid', 'employeeid', 'admissionno', 'enrolmentno') });
      setFile({ ...p, name: f.name });
    } catch (err) { toast.error(errorText(err)); }
  };
  const run = async () => {
    setBusy(true); setErrors(null);
    const used = new Set(Object.values(map).filter(Boolean));
    const rows = file.rows.map((r) => ({
      name: map.name ? r[map.name] : '', email: map.email ? r[map.email] : '', externalRef: map.externalRef ? r[map.externalRef] : '',
      data: Object.fromEntries(file.headers.filter((h) => !used.has(h) && camel(h)).map((h) => [camel(h), r[h]])),
    }));
    try {
      const res = await ws.api.importRecipients(rows);
      toast.success(`${res.created} added, ${res.updated} updated`);
      onDone();
    } catch (e) {
      setErrors((e.details?.rows || []).map((x) => ({ line: file.rows[x.row - 1]?._row, msg: Object.values(x.errors).join(' ') })));
      toast.error(errorText(e));
    } finally { setBusy(false); }
  };
  return (
    <Modal title="Import recipients" wide onClose={onClose} actions={file && <>
      <button type="button" className="btn ghost" onClick={onClose}>Cancel</button>
      <button type="button" className="btn primary" disabled={busy || !map.name} onClick={run}>Import {file.total} row(s)</button></>}>
      {!file ? (
        <div className="stack">
          <p>CSV or XLSX with a header row. Rows with a reference (or, without one, an e-mail) that already exists update that recipient. Other columns are saved as details.</p>
          <label className="btn primary" style={{ alignSelf: 'flex-start' }}><Upload size={14} /> Choose file<input type="file" accept=".csv,.xlsx" hidden onChange={pick} /></label>
        </div>
      ) : (
        <div className="stack">
          <p><b>{file.name}</b>: {file.total} rows.</p>
          <div className="form-grid">
            {[['name', 'Name column *'], ['email', 'E-mail column'], ['externalRef', 'Reference column']].map(([k, l]) => (
              <label className="field" key={k}><span className="field-label">{l}</span>
                <select value={map[k]} onChange={(e) => setMap({ ...map, [k]: e.target.value })}><option value="">—</option>
                  {file.headers.map((h) => <option key={h}>{h}</option>)}</select></label>))}
          </div>
          <p className="muted small">Saved as details: {file.headers.filter((h) => !Object.values(map).includes(h)).map((h) => camel(h)).filter(Boolean).join(', ') || 'none'}</p>
          {errors?.length > 0 && <div className="alert error small">Nothing was imported. Fix these rows in your file and try again:
            {errors.slice(0, 30).map((x, i) => <div key={i}>Line {x.line}: {x.msg}</div>)}</div>}
        </div>
      )}
    </Modal>
  );
}
