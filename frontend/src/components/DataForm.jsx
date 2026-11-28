import { useId, useState } from 'react';
import toast from 'react-hot-toast';
import { Upload, X } from 'lucide-react';
import { errorText } from './ui.jsx';

const isIso = (v) => /^\d{4}-\d{2}-\d{2}$/.test(v || '');

/**
 * The data-entry form generated from a template's fields: one control per field, by type, with the
 * required marker, help text, default and the server's error for that field. Used by the template
 * editor's test data, single issuing and batch row correction, so all three stay in step with the design.
 */
export default function DataForm({ fields, values, onChange, errors = {}, api, assets = [], disabled, compact }) {
  const set = (k, v) => onChange({ ...values, [k]: v });
  if (!fields?.length) return <p className="muted small">This template has no fields yet.</p>;
  return (
    <div className={`data-form${compact ? ' compact' : ''}`}>
      {fields.map((f) => (
        <FieldControl key={f.key} f={f} value={values?.[f.key] ?? ''} onChange={(v) => set(f.key, v)} error={errors[f.key]}
          api={api} assets={assets} disabled={disabled} />
      ))}
    </div>
  );
}

function FieldControl({ f, value, onChange, error, api, assets, disabled }) {
  const id = useId();
  const label = f.label || f.key;
  let control;
  switch (f.type) {
    case 'date':
      control = isIso(value) || !value
        ? <input id={id} type="date" value={value} disabled={disabled} onChange={(e) => onChange(e.target.value)} />
        : <input id={id} value={value} disabled={disabled} onChange={(e) => onChange(e.target.value)} placeholder="YYYY-MM-DD" />;
      break;
    case 'number':
      control = <input id={id} type="number" step="any" value={value} min={f.min ?? undefined} max={f.max ?? undefined} disabled={disabled}
        onChange={(e) => onChange(e.target.value)} />;
      break;
    case 'email':
      control = <input id={id} type="email" value={value} disabled={disabled} onChange={(e) => onChange(e.target.value)} />;
      break;
    case 'select':
      control = (
        <select id={id} value={value} disabled={disabled} onChange={(e) => onChange(e.target.value)}>
          <option value="">{f.required ? 'Choose…' : '—'}</option>
          {(f.options || []).filter(Boolean).map((o) => <option key={o} value={o}>{o}</option>)}
          {value && !(f.options || []).some((o) => o.toLowerCase() === String(value).toLowerCase()) && <option value={value}>{value} (not an option)</option>}
        </select>
      );
      break;
    case 'image':
      control = <ImageValue id={id} value={value} onChange={onChange} api={api} assets={assets} disabled={disabled} />;
      break;
    default:
      control = (f.maxLength || 500) > 300
        ? <textarea id={id} rows={3} value={value} maxLength={f.maxLength || 500} disabled={disabled} onChange={(e) => onChange(e.target.value)} />
        : <input id={id} value={value} maxLength={f.maxLength || 500} disabled={disabled} onChange={(e) => onChange(e.target.value)} />;
  }
  return (
    <div className={`field${error ? ' has-error' : ''}`}>
      <label className="field-label" htmlFor={id}>{label}{f.required && <span className="req"> *</span>}</label>
      {control}
      {error ? <span className="field-error">{error}</span>
        : (f.help || f.defaultValue) && <span className="field-hint">{f.help}{f.help && f.defaultValue ? ' · ' : ''}{f.defaultValue ? `Default: ${f.defaultValue}` : ''}</span>}
    </div>
  );
}

/** An image field's value: an uploaded picture ("asset:ID") or the name of a library image. */
function ImageValue({ id, value, onChange, api, assets, disabled }) {
  const [busy, setBusy] = useState(false);
  const assetId = String(value).startsWith('asset:') ? String(value).slice(6) : null;
  const pick = async (e) => {
    const file = e.target.files?.[0];
    e.target.value = '';
    if (!file || !api) return;
    setBusy(true);
    try {
      const a = await api.uploadAsset(file, null, 'upload');
      onChange(a.ref);
    } catch (err) { toast.error(errorText(err)); } finally { setBusy(false); }
  };
  return (
    <div className="image-input">
      {assetId && api ? <img src={api.assetUrl(assetId)} alt="" /> : value ? <span className="chip">{value}</span> : <span className="muted small">No image</span>}
      {!disabled && (
        <>
          <label className="btn small" htmlFor={id}><Upload size={12} /> {busy ? 'Uploading…' : 'Upload'}</label>
          <input id={id} type="file" accept="image/png,image/jpeg,image/gif" hidden onChange={pick} />
          {assets.length > 0 && (
            <select aria-label="Library image" value={!assetId ? value : ''} onChange={(e) => onChange(e.target.value)} style={{ width: 'auto' }}>
              <option value="">Library…</option>
              {assets.map((a) => <option key={a.id} value={a.name}>{a.name}</option>)}
            </select>
          )}
          {value && <button type="button" className="icon-btn" title="Remove" onClick={() => onChange('')}><X size={14} /></button>}
        </>
      )}
    </div>
  );
}

/** Example values for a template's fields (preview presets). */
export function sampleValues(fields, mode, current = {}) {
  const out = {};
  for (const f of fields) {
    if (mode === 'blank-optional' && !f.required) { out[f.key] = ''; continue; }
    if (mode === 'long' && (f.type === 'text' || !f.type)) {
      const max = Math.min(f.maxLength || 500, 160);
      const base = 'Maximilian Alexander Montgomery-Fitzgerald Wolfeschlegelsteinhausen ';
      out[f.key] = base.repeat(4).slice(0, max).trim();
      continue;
    }
    out[f.key] = current[f.key] || f.defaultValue || example(f);
  }
  return out;
}

function example(f) {
  switch (f.type) {
    case 'date': return new Date().toISOString().slice(0, 10);
    case 'number': return '42';
    case 'email': return 'jane.doe@example.com';
    case 'select': return (f.options || [])[0] || '';
    case 'image': return '';
    default: return f.label || f.key;
  }
}
