import { useContext } from 'react';
import toast from 'react-hot-toast';
import { InsertTarget } from './fields.jsx';
import { useWorkspace } from '../workspace.jsx';

const GROUPS = (fields, kit) => [
  { title: 'Brand kit (Settings → Brand kit)', items: [
    { label: 'Tagline', text: '{{brand.tagline}}' },
    ...(kit?.copy || []).map((c) => ({ label: c.title || c.key, text: `{{brand.copy.${c.key}}}` })),
    ...(kit?.signatories || []).flatMap((s) => [{ label: `${s.name} (name)`, text: `{{brand.signatories.${s.key}.name}}` },
      { label: `${s.name} (title)`, text: `{{brand.signatories.${s.key}.title}}` }]),
  ] },
  { title: 'Your fields', items: fields.map((f) => ({ label: f.label || f.key, text: f.type === 'date' ? `{{formatDate ${f.key} "d MMMM yyyy"}}` : `{{${f.key}}}` })) },
  { title: 'Certificate', items: [
    { label: 'Certificate number', text: '{{certificate.number}}' },
    { label: 'Issue date', text: '{{formatDate certificate.issueDate "d MMMM yyyy"}}' },
    { label: 'Verification link', text: '{{certificate.verifyUrl}}' },
  ] },
  { title: 'Organisation (Settings → Branding)', items: [
    { label: 'Name', text: '{{org.name}}' }, { label: 'Address', text: '{{org.address}}' }, { label: 'Phone', text: '{{org.phone}}' },
    { label: 'E-mail', text: '{{org.email}}' }, { label: 'Website', text: '{{org.website}}' },
  ] },
  { title: 'Formatting', items: [
    { label: 'UPPER CASE', text: '{{upper recipientName}}' }, { label: 'Date in words', text: '{{dateInWords date}}' },
    { label: 'Number in words', text: '{{numberInWords amount}}' }, { label: 'Fallback when blank', text: '{{default field "—"}}' },
    { label: 'Only when filled', text: '{{#if field}}…{{/if}}' }, { label: 'Library image', text: '{{img:name}}' },
  ] },
];

/** Click a chip to insert its placeholder at the cursor of the focused text box (or copy it). */
export default function Palette({ fields }) {
  const target = useContext(InsertTarget);
  const kit = useWorkspace()?.brandKit;
  const insert = (text) => {
    if (target.current) target.current.insert(text);
    else navigator.clipboard?.writeText(text).then(() => toast.success('Copied. Click into a text box first to insert directly.'));
  };
  return (
    <div className="palette pad">
      <p className="muted small">Click into a text box in the block settings, then click a chip to insert it there.</p>
      {GROUPS(fields || [], kit).map((g) => (
        <div className="palette-group" key={g.title}>
          <h4>{g.title}</h4>
          <div className="palette-items">
            {g.items.length ? g.items.map((it) => (
              <button type="button" className="chip" key={it.text} title={it.text} onMouseDown={(e) => e.preventDefault()} onClick={() => insert(it.text)}>{it.label}</button>
            )) : <p className="muted small">No fields yet.</p>}
          </div>
        </div>
      ))}
    </div>
  );
}
