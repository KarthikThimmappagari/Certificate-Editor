import { ArrowDown, ArrowUp, Plus, Trash2, AlertTriangle } from 'lucide-react';

export const FIELD_TYPES = [
  { value: 'text', label: 'Text' }, { value: 'date', label: 'Date' }, { value: 'number', label: 'Number' },
  { value: 'select', label: 'Dropdown' }, { value: 'email', label: 'E-mail' }, { value: 'image', label: 'Image' },
];
const SYSTEM = new Set(['certificate', 'org', 'meta', 'this', 'else', '@index', 'img']);
const HELPERS = new Set(['formatDate', 'upper', 'lower', 'title', 'default', 'fixed', 'today', 'dateInWords', 'numberInWords', 'eq',
  'if', 'unless', 'each', 'with', 'ifImage', 'barcode', 'qrCode', 'inc', 'lookup']);

const toKey = (label) => {
  const words = label.replace(/[^A-Za-z0-9 ]/g, ' ').trim().split(/\s+/).filter(Boolean);
  const k = words.map((w, i) => (i === 0 ? w.toLowerCase() : w[0].toUpperCase() + w.slice(1).toLowerCase())).join('');
  return /^[A-Za-z]/.test(k) ? k.slice(0, 40) : `field${k}`.slice(0, 40);
};

/** Placeholder names a design or HTML template refers to (first path segment), minus helpers and built-ins. */
export function referencedKeys(source) {
  const keys = new Set();
  const re = /\{\{\{?\s*[#/^]?\s*([^{}]*?)\s*\}?\}\}/g;
  let m;
  while ((m = re.exec(source))) {
    for (const tok of m[1].split(/\s+/)) {
      const t = tok.replace(/^\(|\)$/g, '');
      if (!/^[A-Za-z@][\w.]*$/.test(t) || t.includes('=')) continue;
      const head = t.split('.')[0];
      if (HELPERS.has(head) || SYSTEM.has(head) || t.startsWith('img:')) continue;
      keys.add(head);
    }
  }
  return keys;
}

/**
 * The template's inputs. Each field becomes a form control, a CSV column and a validation rule, and
 * is used in the design as {{key}}.
 */
export default function FieldsEditor({ fields, onChange, used, disabled }) {
  const list = fields || [];
  const set = (i, patch) => onChange(list.map((f, j) => (j === i ? { ...f, ...patch } : f)));
  const move = (i, d) => {
    const j = i + d;
    if (j < 0 || j >= list.length) return;
    const next = [...list];
    [next[i], next[j]] = [next[j], next[i]];
    onChange(next);
  };
  const add = () => {
    let n = list.length + 1;
    while (list.some((f) => f.key === `field${n}`)) n++;
    onChange([...list, { key: `field${n}`, label: `Field ${n}`, type: 'text', required: false, disclose: false }]);
  };
  const defined = new Set(list.map((f) => f.key));
  const undefinedRefs = [...(used || [])].filter((k) => !defined.has(k));

  return (
    <fieldset className="plain stack" disabled={disabled}>
      <p className="muted small">Each field becomes an input on the issue form and a column in batch files. Use it in the design as <code>{'{{key}}'}</code>.</p>
      {undefinedRefs.length > 0 && (
        <div className="alert warn small"><AlertTriangle size={14} /> The design uses {undefinedRefs.map((k) => <code key={k}>{k}</code>)
          .reduce((a, b) => [a, ', ', b])}, which {undefinedRefs.length === 1 ? 'is' : 'are'} not a field. Add {undefinedRefs.length === 1 ? 'it' : 'them'} below or the value will print blank.
          <button type="button" className="btn small ghost" onClick={() => onChange([...list, ...undefinedRefs.map((k) => ({ key: k, label: k, type: 'text', required: false, disclose: false }))])}>Add</button>
        </div>
      )}
      {list.map((f, i) => (
        <div className="field-card" key={i}>
          <div className="field-card-head">
            <b>{f.label || f.key}</b>
            {used && !used.has(f.key) && <span className="badge" title="Not used in the design">unused</span>}
            <div className="spacer" />
            <button type="button" className="icon-btn" title="Up" onClick={() => move(i, -1)}><ArrowUp size={12} /></button>
            <button type="button" className="icon-btn" title="Down" onClick={() => move(i, 1)}><ArrowDown size={12} /></button>
            <button type="button" className="icon-btn danger" title="Remove" onClick={() => onChange(list.filter((_, j) => j !== i))}><Trash2 size={12} /></button>
          </div>
          <div className="form-grid">
            <label className="field"><span className="field-label">Label</span>
              <input value={f.label || ''} onChange={(e) => {
                const label = e.target.value;
                const autoKey = !f.key || f.key === toKey(f.label || '') || /^field\d+$/.test(f.key);
                set(i, autoKey ? { label, key: toKey(label) || f.key } : { label });
              }} /></label>
            <label className="field"><span className="field-label">Key (placeholder)</span>
              <input className="mono" value={f.key} onChange={(e) => set(i, { key: e.target.value.replace(/[^A-Za-z0-9_]/g, '') })} /></label>
            <label className="field"><span className="field-label">Type</span>
              <select value={f.type} onChange={(e) => set(i, { type: e.target.value })}>
                {FIELD_TYPES.map((t) => <option key={t.value} value={t.value}>{t.label}</option>)}</select></label>
            <label className="field"><span className="field-label">Default (optional)</span>
              <input value={f.defaultValue || ''} disabled={f.type === 'image'} onChange={(e) => set(i, { defaultValue: e.target.value })} /></label>
            {f.type === 'select' && (
              <label className="field wide"><span className="field-label">Choices (one per line)</span>
                <textarea rows={3} value={(f.options || []).join('\n')} onChange={(e) => set(i, { options: e.target.value.split('\n') })} /></label>
            )}
            {f.type === 'number' && (
              <>
                <label className="field"><span className="field-label">Min</span>
                  <input type="number" value={f.min ?? ''} onChange={(e) => set(i, { min: e.target.value === '' ? null : Number(e.target.value) })} /></label>
                <label className="field"><span className="field-label">Max</span>
                  <input type="number" value={f.max ?? ''} onChange={(e) => set(i, { max: e.target.value === '' ? null : Number(e.target.value) })} /></label>
              </>
            )}
            {f.type === 'text' && (
              <label className="field"><span className="field-label">Max length</span>
                <input type="number" min={1} max={5000} value={f.maxLength ?? ''} placeholder="500"
                  onChange={(e) => set(i, { maxLength: e.target.value === '' ? null : Number(e.target.value) })} /></label>
            )}
            <label className="field wide"><span className="field-label">Help text (optional)</span>
              <input value={f.help || ''} onChange={(e) => set(i, { help: e.target.value })} /></label>
            <div className="toggles">
              <label className="toggle"><input type="checkbox" checked={!!f.required} onChange={(e) => set(i, { required: e.target.checked })} /> Required</label>
              <label className="toggle" title="Shown on the public verification page"><input type="checkbox" checked={!!f.disclose}
                disabled={f.type === 'image'} onChange={(e) => set(i, { disclose: e.target.checked })} /> Show when verified</label>
            </div>
          </div>
        </div>
      ))}
      <button type="button" className="btn small" onClick={add}><Plus size={12} /> Add field</button>
    </fieldset>
  );
}
