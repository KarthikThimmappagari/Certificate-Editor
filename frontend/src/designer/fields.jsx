// Form controls for the property panel. Text inputs register themselves as the insertion target
// when focused, so clicking a field in the palette drops {{field}} at the cursor.
import { createContext, useContext, useId, useRef } from 'react';
import { Upload, X } from 'lucide-react';
import toast from 'react-hot-toast';

export const InsertTarget = createContext({ current: null });

// Every control gets a unique id/name (accessibility and autofill), and the controls inside a Field
// are labelled by its label.
const FieldLabel = createContext(undefined);

function useControlProps() {
  const id = useId();
  return { id, name: id, 'aria-labelledby': useContext(FieldLabel) };
}

export function Field({ label, hint, children, wide }) {
  const labelId = useId();
  return (
    <div className={`field${wide ? ' wide' : ''}`}>
      <span className="field-label" id={labelId}>{label}</span>
      <FieldLabel.Provider value={labelId}>{children}</FieldLabel.Provider>
      {hint && <span className="field-hint">{hint}</span>}
    </div>
  );
}

function useInsertable(value, onChange) {
  const target = useContext(InsertTarget);
  const ref = useRef(null);
  // The latest value/onChange, read at insert time: the palette click comes after further typing.
  const latest = useRef({ value, onChange });
  latest.current = { value, onChange };
  const onFocus = () => {
    target.current = {
      insert: (text) => {
        const { value: current, onChange: change } = latest.current;
        const el = ref.current;
        const v = current ?? '';
        const start = el?.selectionStart ?? v.length;
        const end = el?.selectionEnd ?? v.length;
        change(v.slice(0, start) + text + v.slice(end));
        requestAnimationFrame(() => {
          if (!el) return;
          el.focus();
          el.setSelectionRange(start + text.length, start + text.length);
        });
      },
    };
  };
  return { ref, onFocus };
}

export function Text({ value, onChange, placeholder, mono }) {
  const { ref, onFocus } = useInsertable(value, onChange);
  const control = useControlProps();
  return (
    <input {...control} ref={ref} className={mono ? 'mono' : ''} value={value ?? ''} placeholder={placeholder}
      onFocus={onFocus} onChange={(e) => onChange(e.target.value)} />
  );
}

export function TextArea({ value, onChange, rows = 4, mono, placeholder }) {
  const { ref, onFocus } = useInsertable(value, onChange);
  const control = useControlProps();
  return (
    <textarea {...control} ref={ref} rows={rows} className={mono ? 'mono' : ''} value={value ?? ''} placeholder={placeholder}
      onFocus={onFocus} onChange={(e) => onChange(e.target.value)} />
  );
}

// Rounds away floating-point noise (1.350000023841858 -> 1.35) so it is neither shown nor stored.
const cleanNumber = (n) => (typeof n === 'number' && Number.isFinite(n) ? Number(n.toFixed(4)) : n);

// step="any" by default: millimetre values such as 1.5 are valid (the arrows still move by 1).
export function Num({ value, onChange, min, max, step = 'any' }) {
  const control = useControlProps();
  return (
    <input {...control} type="number" value={typeof value === 'number' ? cleanNumber(value) : (value ?? '')} min={min} max={max} step={step}
      onChange={(e) => onChange(e.target.value === '' ? 0 : cleanNumber(Number(e.target.value)))} />
  );
}

export function Select({ value, onChange, options }) {
  const control = useControlProps();
  return (
    <select {...control} value={value ?? ''} onChange={(e) => onChange(e.target.value)}>
      {options.map((o) => (typeof o === 'string'
        ? <option key={o} value={o}>{o}</option>
        : <option key={o.value} value={o.value}>{o.label}</option>))}
    </select>
  );
}

export function Toggle({ checked, onChange, label }) {
  const id = useId();
  return (
    <label className="toggle">
      <input id={id} name={id} type="checkbox" checked={!!checked} onChange={(e) => onChange(e.target.checked)} />
      <span>{label}</span>
    </label>
  );
}

export function Color({ value, onChange, allowEmpty = true }) {
  const hex = /^#[0-9a-f]{6}$/i.test(value || '') ? value : '#000000';
  const control = useControlProps();
  return (
    <div className="color">
      <input id={`${control.id}-picker`} name={`${control.name}-picker`} aria-labelledby={control['aria-labelledby']}
        type="color" value={hex} onChange={(e) => onChange(e.target.value)} />
      <input {...control} className="mono" value={value ?? ''} placeholder={allowEmpty ? 'default' : ''} onChange={(e) => onChange(e.target.value)} />
      {allowEmpty && value && <button type="button" className="icon-btn" title="Clear" onClick={() => onChange('')}><X size={12} /></button>}
    </div>
  );
}

const MAX_IMAGE_BYTES = 400 * 1024;

/** Image picker that stores the picture inline as a data: URI (prints anywhere, no file hosting). */
export function ImageInput({ value, onChange }) {
  const fileId = useId();
  const pick = (e) => {
    const file = e.target.files?.[0];
    e.target.value = '';
    if (!file) return;
    if (!file.type.startsWith('image/')) return toast.error('Please choose an image file');
    if (file.size > MAX_IMAGE_BYTES) return toast.error('Image is larger than 400 KB. Please use a smaller image.');
    const reader = new FileReader();
    reader.onload = () => onChange(reader.result);
    reader.readAsDataURL(file);
  };
  return (
    <div className="image-input">
      {value ? <img src={value} alt="" /> : <span className="muted">No image</span>}
      <label className="btn small">
        <Upload size={12} /> Upload
        <input id={fileId} name={fileId} type="file" accept="image/*" hidden onChange={pick} />
      </label>
      {value && <button type="button" className="btn small ghost" onClick={() => onChange('')}>Remove</button>}
    </div>
  );
}

/** Pick an image from the image library by name (templates refer to it as {{img:name}}). */
export function AssetSelect({ value, onChange, assets = [] }) {
  const control = useControlProps();
  const images = assets || [];
  const known = images.some((a) => a.name.toLowerCase() === String(value || '').toLowerCase());
  return (
    <select {...control} value={value ?? ''} onChange={(e) => onChange(e.target.value)}>
      <option value="">{images.length ? 'Choose an image…' : 'No images yet: upload one in the Images tab'}</option>
      {images.map((a) => <option key={a.id} value={a.name}>{a.name}</option>)}
      {value && !known && <option value={value}>{value} (not in the image library)</option>}
    </select>
  );
}
