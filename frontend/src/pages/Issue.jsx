import { useEffect, useMemo, useRef, useState } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import toast from 'react-hot-toast';
import { AlertTriangle, CheckCircle2, Clock, Download, Eye, FileDown, FileSpreadsheet, Mail, RefreshCw, Search, Upload, X } from 'lucide-react';
import { useWorkspace, can } from '../workspace.jsx';
import { newKey, openBlob } from '../api.js';
import { Empty, Modal, PageHead, Spinner, StatusBadge, errorText, useLoad } from '../components/ui.jsx';
import DataForm from '../components/DataForm.jsx';

export default function Issue() {
  const ws = useWorkspace();
  const [params, setParams] = useSearchParams();
  const { data: templates } = useLoad(() => ws.api.templates(), [ws.id]);
  const published = (templates || []).filter((t) => t.publishedVersion);
  const templateId = params.get('template') || '';
  const mode = params.get('mode') || 'single';
  const set = (k, v) => { const p = new URLSearchParams(params); p.set(k, v); setParams(p, { replace: true }); };

  if (!can(ws, 'ISSUE')) return <div className="page"><Empty title="Issuing is for issuers and owners">Ask a workspace owner for the issuer role.</Empty></div>;
  return (
    <div className="page">
      <PageHead title="Issue certificates" sub="Certificates are issued from a template's published version. Each gets a unique number and a stored PDF." />
      {templates && !published.length ? (
        <Empty title="No published templates">Publish a template first. <Link to={`/w/${ws.id}/templates`}>Go to templates</Link></Empty>
      ) : (
        <>
          <div className="issue-head">
            <label className="field"><span className="field-label">Template</span>
              <select value={templateId} onChange={(e) => set('template', e.target.value)}>
                <option value="">Choose a published template…</option>
                {published.map((t) => <option key={t.id} value={t.id}>{t.name} (v{t.publishedVersion})</option>)}
              </select></label>
            <div className="segmented" role="tablist">
              <button type="button" role="tab" aria-selected={mode === 'single'} className={mode === 'single' ? 'active' : ''} onClick={() => set('mode', 'single')}>One certificate</button>
              <button type="button" role="tab" aria-selected={mode === 'batch'} className={mode === 'batch' ? 'active' : ''} onClick={() => set('mode', 'batch')}>Batch from a file</button>
            </div>
          </div>
          {!templateId ? <p className="muted">Choose a template to continue.</p>
            : mode === 'single' ? <Single key={templateId} templateId={templateId} renewId={params.get('renew')} /> : <Batch key={templateId} templateId={templateId} />}
        </>
      )}
    </div>
  );
}

// ---------------------------------------------------------------------------- options

/** Expiry and e-mail options shared by single and batch issuing. value: { validity, months, date, sendEmail } */
export function IssueOptions({ value, onChange, batch, hasEmailField }) {
  const canShare = can(useWorkspace(), 'SHARE');
  const set = (k, v) => onChange({ ...value, [k]: v });
  return (
    <div className="issue-options">
      <label className="field"><span className="field-label">Expiry</span>
        <div className="row-actions">
          <select value={value.validity} onChange={(e) => set('validity', e.target.value)} aria-label="Expiry">
            <option value="none">Does not expire</option>
            <option value="months">Valid for a number of months</option>
            {!batch && <option value="date">Valid until a date</option>}
          </select>
          {value.validity === 'months' && (
            <select value={value.months} onChange={(e) => set('months', Number(e.target.value))} aria-label="Months">
              {[1, 3, 6, 12, 18, 24, 36, 60].map((m) => <option key={m} value={m}>{m} month{m === 1 ? '' : 's'}</option>)}
            </select>)}
          {value.validity === 'date' && <input type="date" value={value.date} onChange={(e) => set('date', e.target.value)} aria-label="Expiry date" style={{ width: 'auto' }} />}
        </div>
      </label>
      <label className="toggle" title={hasEmailField ? '' : 'This template has no e-mail field'}>
        <input type="checkbox" checked={value.sendEmail} disabled={!hasEmailField || !canShare} onChange={(e) => set('sendEmail', e.target.checked)} />
        <Mail size={14} /> E-mail {batch ? 'each certificate to its recipient as it is issued' : 'the certificate to the recipient'}
      </label>
      <p className="muted small">Expired certificates show as expired on the verification page. Templates can print the date with <code>{'{{certificate.expiryDate}}'}</code>.</p>
    </div>
  );
}

const defaultOptions = { validity: 'none', months: 12, date: '', sendEmail: false };
const optionPayload = (o) => ({
  validityMonths: o.validity === 'months' ? o.months : undefined,
  expiresOn: o.validity === 'date' && o.date ? o.date : undefined,
  sendEmail: o.sendEmail || undefined,
});
const hasEmail = (fields) => (fields || []).some((f) => f.type === 'email' || f.key === 'recipientEmail');

// ---------------------------------------------------------------------------- single

function Single({ templateId, renewId }) {
  const ws = useWorkspace();
  const [opts, setOpts] = useState(defaultOptions);
  const [fields, setFields] = useState(null);
  const [values, setValues] = useState({});
  const [errors, setErrors] = useState({});
  const [recipient, setRecipient] = useState(null);
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState(null);
  const [previewHtml, setPreviewHtml] = useState(null);
  const [assets, setAssets] = useState([]);
  // One key per certificate being prepared: a retry or double-click returns the same certificate.
  const key = useRef(newKey());

  useEffect(() => {
    // The form comes from the published version's fields (validate an empty row to get them).
    ws.api.publishedFields(templateId).then((r) => {
      setFields(r.fields);
      const defaults = {};
      r.fields.forEach((f) => { if (f.defaultValue) defaults[f.key] = f.defaultValue; });
      setValues(defaults);
      if (renewId) {
        // Renewal: start from the earlier certificate's values (only fields this version still has).
        ws.api.certificate(renewId).then((c) => {
          const keys = new Set(r.fields.map((f) => f.key));
          const v = { ...defaults };
          Object.entries(c.values || {}).forEach(([k, val]) => { if (keys.has(k)) v[k] = val; });
          setValues(v);
          setOpts((o) => ({ ...o, validity: c.expiresOn ? 'months' : o.validity }));
          toast(`Renewing ${c.certificateNo}: check the details, then issue.`);
        }).catch(() => {});
      }
    }).catch((e) => toast.error(errorText(e)));
    ws.api.assets().then(setAssets).catch(() => {});
  }, [ws.api, templateId]);

  const pickRecipient = (r) => {
    setRecipient(r);
    if (!r) return;
    const keys = new Set((fields || []).map((f) => f.key));
    const v = { ...values };
    Object.entries(r.data || {}).forEach(([k, val]) => { if (keys.has(k)) v[k] = val; });
    if (keys.has('recipientName')) v.recipientName = r.name;
    if (keys.has('recipientEmail') && r.email) v.recipientEmail = r.email;
    setValues(v);
  };

  const issue = async () => {
    setBusy(true); setErrors({});
    try {
      const c = await ws.api.issue(Number(templateId), values, recipient?.id, key.current, optionPayload(opts));
      setResult(c);
      toast.success(`Issued ${c.certificateNo}`);
      if (c.emailSkipped) toast(c.emailSkipped, { icon: '✉️' });
    } catch (e) {
      if (e.details?.fields) setErrors(e.details.fields);
      toast.error(errorText(e), { duration: 6000 });
    } finally { setBusy(false); }
  };
  const preview = async () => {
    try { setPreviewHtml(await ws.api.previewPublished(templateId, values)); } catch (e) { toast.error(errorText(e)); }
  };
  const again = () => { key.current = newKey(); setResult(null); setRecipient(null); setErrors({}); };

  if (!fields) return <Spinner label="Loading form…" />;
  if (result) {
    return (
      <div className="card success-card">
        <CheckCircle2 size={36} className="ok-icon" />
        <h2>Certificate {result.certificateNo} issued</h2>
        <p>For <b>{result.recipientName || '—'}</b> · {result.templateName} v{result.templateVersion}
          {result.expiresOn && <> · valid until <b>{result.expiresOn}</b></>}</p>
        {opts.sendEmail && !result.emailSkipped && <p className="muted small"><Mail size={13} /> Being e-mailed to {result.recipientEmail}. Delivery status is in the issuance history.</p>}
        <div className="row-actions" style={{ justifyContent: 'center' }}>
          <a className="btn primary" href={ws.api.certificatePdfUrl(result.id)}><Download size={14} /> Download PDF</a>
          <a className="btn" href={ws.api.certificatePdfUrl(result.id, true)} target="_blank" rel="noreferrer"><Eye size={14} /> Open</a>
          {result.verifyUrl && <a className="btn" href={result.verifyUrl} target="_blank" rel="noreferrer">Verification page</a>}
          <button type="button" className="btn" onClick={again}>Issue another</button>
        </div>
      </div>
    );
  }
  return (
    <div className="issue-grid">
      <div className="card">
        <RecipientPicker value={recipient} onChange={pickRecipient} />
        <DataForm fields={fields} values={values} onChange={setValues} errors={errors} api={ws.api} assets={assets} />
        <IssueOptions value={opts} onChange={setOpts} hasEmailField={hasEmail(fields)} />
        <div className="row-actions" style={{ marginTop: 16 }}>
          <button type="button" className="btn" onClick={preview}><Eye size={14} /> Preview</button>
          <button type="button" className="btn primary" disabled={busy} onClick={issue}>{busy ? 'Issuing…' : 'Issue certificate'}</button>
        </div>
        <p className="muted small">Values are checked against the template before anything is issued. Previews are not numbered and not recorded.</p>
      </div>
      {previewHtml && (
        <Modal title="Preview (not issued)" wide onClose={() => setPreviewHtml(null)} actions={<>
          <button type="button" className="btn" onClick={async () => openBlob(await ws.api.previewPublishedPdf(templateId, values))}><FileDown size={14} /> PDF</button>
          <button type="button" className="btn primary" onClick={() => setPreviewHtml(null)}>Close</button></>}>
          <iframe title="Preview" className="preview-frame" sandbox="" srcDoc={previewHtml} />
        </Modal>
      )}
    </div>
  );
}

function RecipientPicker({ value, onChange }) {
  const ws = useWorkspace();
  const [q, setQ] = useState('');
  const [items, setItems] = useState([]);
  const [open, setOpen] = useState(false);
  useEffect(() => {
    if (!open) return undefined;
    const t = setTimeout(() => ws.api.recipients({ q, size: 8 }).then((r) => setItems(r.items)).catch(() => {}), 250);
    return () => clearTimeout(t);
  }, [q, open, ws.api]);
  if (value) {
    return (
      <div className="picked">Saved recipient: <b>{value.name}</b> {value.email && <span className="muted">{value.email}</span>}
        <button type="button" className="icon-btn" title="Clear" onClick={() => onChange(null)}><X size={14} /></button>
        <div className="muted small">Their saved details filled the matching fields. You can still edit the values for this certificate.</div></div>
    );
  }
  return (
    <div className="recipient-search">
      <div className="search"><Search size={14} />
        <input placeholder="Fill from a saved recipient (optional)…" value={q} onFocus={() => setOpen(true)} onChange={(e) => setQ(e.target.value)} /></div>
      {open && items.length > 0 && (
        <div className="suggest" onMouseLeave={() => setOpen(false)}>
          {items.map((r) => <button type="button" key={r.id} onClick={() => { onChange(r); setOpen(false); }}>{r.name}<span className="muted small"> {r.email || r.externalRef || ''}</span></button>)}
        </div>
      )}
    </div>
  );
}

// ---------------------------------------------------------------------------- batch

const norm = (s) => String(s || '').toLowerCase().replace(/[^a-z0-9]/g, '');

function Batch({ templateId }) {
  const ws = useWorkspace();
  const [step, setStep] = useState('upload');
  const [file, setFile] = useState(null); // { headers, rows }
  const [fields, setFields] = useState(null);
  const [mapping, setMapping] = useState({});
  const [rows, setRows] = useState([]); // [{ values, exclude }]
  const [check, setCheck] = useState(null);
  const [busy, setBusy] = useState(false);
  const [job, setJob] = useState(null);
  const [editRow, setEditRow] = useState(null);
  const [onlyProblems, setOnlyProblems] = useState(false);
  const [previewHtml, setPreviewHtml] = useState(null);
  const [opts, setOpts] = useState(defaultOptions);
  const jobKey = useRef(newKey());

  useEffect(() => { ws.api.publishedFields(templateId).then((r) => setFields(r.fields)).catch((e) => toast.error(errorText(e))); }, [ws.api, templateId]);

  const upload = async (e) => {
    const f = e.target.files?.[0];
    e.target.value = '';
    if (!f) return;
    setBusy(true);
    try {
      const parsed = await ws.api.parseFile(f);
      if (!parsed.rows.length) throw new Error('The file has a header row but no data rows.');
      setFile({ ...parsed, name: f.name });
      const m = {};
      fields.forEach((fd) => {
        const h = parsed.headers.find((x) => norm(x) === norm(fd.key)) || parsed.headers.find((x) => norm(x) === norm(fd.label));
        m[fd.key] = h || '';
      });
      setMapping(m);
      setStep('map');
    } catch (err) { toast.error(errorText(err), { duration: 6000 }); } finally { setBusy(false); }
  };

  const applyMapping = async () => {
    const mapped = file.rows.map((r) => {
      const values = {};
      fields.forEach((f) => { if (mapping[f.key]) values[f.key] = r[mapping[f.key]] ?? ''; });
      return { values, line: r._row, exclude: false };
    });
    setRows(mapped);
    await validate(mapped);
    setStep('review');
  };

  const active = (list) => list.filter((r) => !r.exclude);
  const validate = async (list = rows) => {
    setBusy(true);
    try {
      const act = active(list);
      if (!act.length) { setCheck(null); return null; }
      const r = await ws.api.validateBatch(templateId, act.map((x) => x.values));
      const byRow = new Map();
      act.forEach((x, i) => byRow.set(x, r.rows[i]));
      setCheck({ summary: r, byRow });
      return r;
    } catch (e) { toast.error(errorText(e)); return null; } finally { setBusy(false); }
  };

  const start = async () => {
    const r = await validate();
    if (!r) return;
    if (r.invalid) return toast.error(`${r.invalid} row(s) still have errors. Fix or exclude them first.`);
    setBusy(true);
    try {
      const j = await ws.api.createJob(Number(templateId), active(rows).map((x) => ({ values: x.values })), jobKey.current, optionPayload(opts));
      setJob(j);
      setStep('run');
    } catch (e) {
      toast.error(errorText(e), { duration: 7000 });
    } finally { setBusy(false); }
  };

  const finished = job && (job.status?.startsWith('COMPLETED') || job.status === 'REJECTED');
  const mailing = job?.delivery?.queued > 0;
  useEffect(() => {
    if (step !== 'run' || !job || (finished && !mailing) || job.status === 'REJECTED') return undefined;
    const t = setTimeout(() => ws.api.job(job.id).then(setJob).catch(() => {}), job.status === 'PENDING_APPROVAL' ? 4000 : 1000);
    return () => clearTimeout(t);
  }, [step, job, finished, mailing, ws.api]);

  const reset = () => { jobKey.current = newKey(); setStep('upload'); setFile(null); setRows([]); setCheck(null); setJob(null); };

  const summary = useMemo(() => {
    if (!check) return null;
    let invalid = 0, dup = 0;
    active(rows).forEach((x) => {
      const c = check.byRow.get(x);
      if (c && Object.keys(c.errors).length) invalid++;
      if (c && (c.duplicateOfRow != null || c.alreadyIssuedAs || c.samePersonAsRow != null)) dup++;
    });
    return { invalid, dup, total: active(rows).length, excluded: rows.length - active(rows).length };
  }, [check, rows]);

  if (!fields) return <Spinner label="Loading…" />;
  return (
    <div className="card">
      <ol className="steps">
        {[['upload', 'Upload'], ['map', 'Match columns'], ['review', 'Review & correct'], ['run', 'Issue']].map(([k, l]) => (
          <li key={k} className={step === k ? 'active' : ''}>{l}</li>))}
      </ol>

      {step === 'upload' && (
        <div className="stack">
          <p>Upload a CSV or Excel (.xlsx) file with one row per certificate and a header row. The sample has one column per template field.</p>
          <div className="row-actions">
            <a className="btn" href={ws.api.sampleCsvUrl(templateId)}><FileSpreadsheet size={14} /> Download sample CSV</a>
            <label className="btn primary"><Upload size={14} /> {busy ? 'Reading…' : 'Upload CSV or XLSX'}
              <input type="file" accept=".csv,.xlsx,text/csv,application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" hidden onChange={upload} /></label>
          </div>
          <FieldsTable fields={fields} />
        </div>
      )}

      {step === 'map' && file && (
        <div className="stack">
          <p><b>{file.name}</b>: {file.total} rows. Match each template field to a column of your file.</p>
          <table className="table">
            <thead><tr><th>Template field</th><th>Column in your file</th><th>First row</th></tr></thead>
            <tbody>{fields.map((f) => (
              <tr key={f.key}>
                <td>{f.label || f.key}{f.required && <span className="req"> *</span>} <code className="small muted">{f.key}</code></td>
                <td><select value={mapping[f.key] || ''} onChange={(e) => setMapping({ ...mapping, [f.key]: e.target.value })}>
                  <option value="">{f.required && !f.defaultValue ? '— not mapped (required!) —' : '— leave blank —'}</option>
                  {file.headers.map((h) => <option key={h} value={h}>{h}</option>)}</select></td>
                <td className="small muted">{mapping[f.key] ? String(file.rows[0][mapping[f.key]] ?? '') : ''}</td>
              </tr>))}</tbody>
          </table>
          <div className="row-actions">
            <button type="button" className="btn ghost" onClick={reset}>Start over</button>
            <button type="button" className="btn primary" disabled={busy} onClick={applyMapping}>Check rows</button>
          </div>
        </div>
      )}

      {step === 'review' && (
        <div className="stack">
          {summary && (
            <div className={`alert ${summary.invalid ? 'error' : summary.dup ? 'warn' : 'ok'}`}>
              {summary.invalid ? <AlertTriangle size={14} /> : <CheckCircle2 size={14} />}{' '}
              {summary.total} row(s) to issue{summary.excluded ? `, ${summary.excluded} excluded` : ''}.{' '}
              {summary.invalid ? `${summary.invalid} with errors: click a row to fix it, or exclude it.` : 'All rows are valid.'}{' '}
              {summary.dup ? `${summary.dup} possible duplicate(s): review them before issuing.` : ''}
            </div>
          )}
          <div className="row-actions">
            <label className="toggle" style={{ gridColumn: 'auto' }}><input type="checkbox" checked={onlyProblems} onChange={(e) => setOnlyProblems(e.target.checked)} /> Only rows needing attention</label>
            <div className="spacer" />
            <button type="button" className="btn small" disabled={busy} onClick={() => validate()}><RefreshCw size={13} /> Re-check</button>
          </div>
          <div className="table-scroll">
            <table className="table batch-table">
              <thead><tr><th>Line</th><th>Include</th>{fields.map((f) => <th key={f.key}>{f.label || f.key}</th>)}<th>Check</th><th /></tr></thead>
              <tbody>
                {rows.map((x, i) => {
                  const c = check?.byRow.get(x);
                  const errs = c?.errors || {};
                  const hasErr = Object.keys(errs).length > 0;
                  const dupe = c && (c.duplicateOfRow != null || c.alreadyIssuedAs || c.samePersonAsRow != null);
                  if (onlyProblems && !hasErr && !dupe) return null;
                  const actIdx = active(rows);
                  return (
                    <tr key={i} className={x.exclude ? 'excluded' : hasErr ? 'row-error' : dupe ? 'row-warn' : ''}>
                      <td className="small">{x.line}</td>
                      <td><input type="checkbox" checked={!x.exclude} aria-label="Include row"
                        onChange={(e) => { const next = rows.map((r, j) => (j === i ? { ...r, exclude: !e.target.checked } : r)); setRows(next); validate(next); }} /></td>
                      {fields.map((f) => <td key={f.key} className={errs[f.key] ? 'cell-error' : ''} title={errs[f.key] || ''}>{String(x.values[f.key] ?? '')}</td>)}
                      <td className="small">
                        {hasErr && <span className="text-error">{Object.values(errs).join(' ')}</span>}
                        {c?.duplicateOfRow != null && <div className="text-warn">Same as line {actIdx[c.duplicateOfRow]?.line}</div>}
                        {c?.samePersonAsRow != null && c.duplicateOfRow == null && <div className="text-warn">Same person as line {actIdx[c.samePersonAsRow]?.line}</div>}
                        {c?.alreadyIssuedAs && <div className="text-warn">Already issued as {c.alreadyIssuedAs}</div>}
                        {c && !hasErr && !dupe && <span className="text-ok">OK</span>}
                      </td>
                      <td className="nowrap">
                        <button type="button" className="btn small" onClick={() => setEditRow(i)}>Edit</button>
                        <button type="button" className="icon-btn" title="Preview this row" onClick={async () => {
                          try { setPreviewHtml(await ws.api.previewPublished(templateId, x.values)); } catch (e) { toast.error(errorText(e)); }
                        }}><Eye size={14} /></button>
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
          <IssueOptions value={opts} onChange={setOpts} batch hasEmailField={hasEmail(fields)} />
          {ws.approval?.requireForBatches && <div className="alert warn small"><Clock size={14} /> This workspace requires approval: the batch waits for an owner to approve it before anything is issued.</div>}
          <div className="row-actions">
            <button type="button" className="btn ghost" onClick={() => setStep('map')}>Back to columns</button>
            <div className="spacer" />
            <button type="button" className="btn primary" disabled={busy || !summary?.total || summary?.invalid > 0} onClick={start}>
              Issue {summary?.total || 0} certificate{summary?.total === 1 ? '' : 's'}</button>
          </div>
        </div>
      )}

      {step === 'run' && job && (
        <div className="stack">
          <div className="row-actions"><h3 style={{ margin: 0 }}>Batch #{job.id}</h3><StatusBadge status={job.status} /></div>
          {job.status === 'PENDING_APPROVAL' && <div className="alert warn"><Clock size={14} /> Waiting for an owner to approve this batch. Owners were e-mailed; nothing is issued until it is approved. You can leave this page.</div>}
          {job.status === 'REJECTED' && <div className="alert error">Rejected{job.decidedByName ? ` by ${job.decidedByName}` : ''}: {job.decisionNote}. Nothing was issued.</div>}
          <div className="progress"><div style={{ width: `${Math.round(((job.succeeded + job.failed) / job.total) * 100)}%` }} />
            {job.failed > 0 && <div className="bad" style={{ width: `${Math.round((job.failed / job.total) * 100)}%` }} />}</div>
          <p>{job.succeeded} issued{job.failed ? `, ${job.failed} failed` : ''} of {job.total}.</p>
          {job.errors?.length > 0 && (
            <div className="alert error small">{job.errors.map((e) => <div key={e.rowIndex}>Row {e.rowIndex + 1}: {e.error}</div>)}</div>
          )}
          <DeliverySummary job={job} onChange={setJob} />
          <div className="row-actions">
            {job.succeeded > 0 && job.status.startsWith('COMPLETED') && <a className="btn primary" href={ws.api.jobZipUrl(job.id)}><Download size={14} /> Download ZIP</a>}
            {job.failed > 0 && job.status.startsWith('COMPLETED') && (
              <button type="button" className="btn" onClick={async () => { try { setJob(await ws.api.retryJob(job.id)); } catch (e) { toast.error(errorText(e)); } }}>
                <RefreshCw size={14} /> Retry failed rows</button>)}
            <Link className="btn" to={`/w/${ws.id}/history?job=${job.id}`}>View in history</Link>
            {finished && <button type="button" className="btn ghost" onClick={reset}>New batch</button>}
          </div>
          {!finished && job.status !== 'PENDING_APPROVAL' && <p className="muted small">You can leave this page; the batch continues on the server.</p>}
        </div>
      )}

      {editRow != null && (
        <Modal title={`Line ${rows[editRow].line}`} onClose={() => setEditRow(null)} actions={<>
          <button type="button" className="btn primary" onClick={() => { setEditRow(null); validate(); }}>Done</button></>}>
          <DataForm fields={fields} values={rows[editRow].values} errors={check?.byRow.get(rows[editRow])?.errors} api={ws.api}
            onChange={(v) => setRows(rows.map((r, j) => (j === editRow ? { ...r, values: v } : r)))} />
        </Modal>
      )}
      {previewHtml && (
        <Modal title="Preview (not issued)" wide onClose={() => setPreviewHtml(null)}>
          <iframe title="Preview" className="preview-frame" sandbox="" srcDoc={previewHtml} />
        </Modal>
      )}
    </div>
  );
}

/** E-mail delivery counts for a batch, with "send" for certificates not sent yet. */
export function DeliverySummary({ job, onChange }) {
  const ws = useWorkspace();
  const d = job.delivery;
  if (!d || !job.status?.startsWith('COMPLETED')) return null;
  const any = d.queued + d.sent + d.logged + d.failed > 0;
  const send = async () => {
    try { const s = await ws.api.sendJob(job.id); onChange({ ...job, delivery: s }); toast.success('E-mails queued'); } catch (e) { toast.error(errorText(e)); }
  };
  return (
    <div className="delivery-summary">
      <div className="row-actions">
        <Mail size={14} />
        {any ? <span className="small">
          {d.sent > 0 && <>{d.sent} submitted to the mail server · </>}{d.delivered > 0 && <span className="text-ok">{d.delivered} confirmed delivered · </span>}
          {d.bounced > 0 && <span className="text-error">{d.bounced} bounced · </span>}{d.logged > 0 && <>{d.logged} logged (SMTP not configured) · </>}
          {d.queued > 0 && <>{d.queued} sending · </>}{d.failed > 0 && <span className="text-error">{d.failed} failed · </span>}
          {d.noEmail} without an e-mail address</span>
          : <span className="small muted">Not e-mailed.</span>}
        {can(ws, 'SHARE') && <button type="button" className="btn small" onClick={send}><Mail size={13} /> {any ? 'Send unsent' : 'E-mail certificates'}</button>}
      </div>
      {d.failures?.length > 0 && <div className="alert error small">{d.failures.map((f) => (
        <div key={f.id}>{f.certificateNo} → {f.email}: {f.error || f.providerStatus?.toLowerCase()}
          {can(ws, 'SHARE') && !f.providerStatus && <button type="button" className="btn small" style={{ marginLeft: 8 }} onClick={async () => {
            try { await ws.api.retryDelivery(f.id); onChange({ ...job, delivery: { ...d, failures: d.failures.filter((x) => x.id !== f.id), queued: d.queued + 1, failed: d.failed - 1 } }); }
            catch (e) { toast.error(errorText(e)); }
          }}>Retry</button>}</div>))}
        <div className="muted">Retrying never re-sends a message already submitted, and never issues a second certificate.</div></div>}
    </div>
  );
}

function FieldsTable({ fields }) {
  const TYPE = { date: 'date (YYYY-MM-DD or DD-MM-YYYY)', number: 'number', select: 'one of the choices', email: 'e-mail', image: 'image library name', text: 'text' };
  return (
    <details>
      <summary className="small">Columns this template expects ({fields.length})</summary>
      <table className="table small"><tbody>{fields.map((f) => (
        <tr key={f.key}><td><code>{f.key}</code></td><td>{f.label}</td><td>{TYPE[f.type] || f.type}{f.type === 'select' ? `: ${(f.options || []).join(', ')}` : ''}</td>
          <td>{f.required ? 'required' : 'optional'}{f.defaultValue ? ` (default ${f.defaultValue})` : ''}</td></tr>))}</tbody></table>
    </details>
  );
}
