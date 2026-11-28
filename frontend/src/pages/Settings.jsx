import { useEffect, useState } from 'react';
import toast from 'react-hot-toast';
import { Copy, Download, KeyRound, Trash2, Upload } from 'lucide-react';
import { useAuth } from '../auth.jsx';
import { useWorkspace, can } from '../workspace.jsx';
import { PageHead, Spinner, confirmDialog, errorText, fmtDate, useLoad } from '../components/ui.jsx';

const ROLES = [
  { value: 'OWNER', label: 'Owner', hint: 'everything, including branding, members, settings and approving batches' },
  { value: 'EDITOR', label: 'Editor', hint: 'designs and publishes templates' },
  { value: 'ISSUER', label: 'Issuer', hint: 'manages recipients, issues and revokes certificates' },
  { value: 'VIEWER', label: 'Viewer', hint: 'read-only: templates, history and downloads' },
];
const copy = (t) => navigator.clipboard?.writeText(t).then(() => toast.success('Copied'));

export default function Settings() {
  const ws = useWorkspace();
  const manage = can(ws, 'MANAGE');
  return (
    <div className="page settings">
      <PageHead title="Settings" sub={manage ? 'Branding, numbering, verification, team and API access for this workspace.' : 'Only owners can change settings.'} />
      <Branding manage={manage} />
      <BrandKit manage={manage} />
      <Numbering manage={manage} />
      <Verification manage={manage} />
      <Approval manage={manage} />
      <Delivery manage={manage} />
      <Members manage={manage} />
      <Permissions manage={manage} />
      {manage && <ApiKeys />}
      {manage && <AuditLog />}
    </div>
  );
}

function Section({ title, sub, children }) {
  return <section className="card"><h2>{title}</h2>{sub && <p className="muted small">{sub}</p>}{children}</section>;
}

function useDraft(section) {
  const ws = useWorkspace();
  const [draft, setDraft] = useState(ws[section]);
  useEffect(() => setDraft(ws[section]), [ws, section]);
  const save = async (extra = {}) => {
    try { await ws.api.saveSettings({ [section]: draft, ...extra }); await ws.reload(); toast.success('Saved'); } catch (e) { toast.error(errorText(e)); }
  };
  return [draft, setDraft, save];
}

function Branding({ manage }) {
  const ws = useWorkspace();
  const [b, setB, save] = useDraft('branding');
  const [name, setName] = useState(ws.name);
  const logo = async (e) => {
    const f = e.target.files?.[0];
    e.target.value = '';
    if (!f) return;
    try { await ws.api.uploadLogo(f); await ws.reload(); toast.success('Logo updated'); } catch (err) { toast.error(errorText(err)); }
  };
  const field = (k, label, type = 'text') => (
    <label className="field"><span className="field-label">{label}</span>
      <input type={type} value={b[k] || ''} disabled={!manage} onChange={(e) => setB({ ...b, [k]: e.target.value })} /></label>);
  return (
    <Section title="Workspace & branding" sub="Printed on certificates as {{org.name}}, {{org.address}}… and shown on the verification page.">
      <div className="form-grid">
        <label className="field"><span className="field-label">Workspace name</span><input value={name} disabled={!manage} onChange={(e) => setName(e.target.value)} /></label>
        {field('orgName', 'Organisation name on certificates')}
        {field('address', 'Address')}{field('phone', 'Phone')}{field('email', 'E-mail', 'email')}{field('website', 'Website (https://…)', 'url')}
        <label className="field"><span className="field-label">Brand colour</span>
          <div className="color"><input type="color" value={b.primaryColor || '#1f3a93'} disabled={!manage} onChange={(e) => setB({ ...b, primaryColor: e.target.value })} />
            <input className="mono" value={b.primaryColor || ''} disabled={!manage} onChange={(e) => setB({ ...b, primaryColor: e.target.value })} /></div></label>
        <div className="field"><span className="field-label">Logo</span>
          <div className="image-input">
            {ws.logoAssetId ? <img src={ws.api.assetUrl(ws.logoAssetId)} alt="Logo" /> : <span className="muted small">No logo</span>}
            {manage && <label className="btn small"><Upload size={12} /> Upload<input type="file" accept="image/png,image/jpeg,image/gif" hidden onChange={logo} /></label>}
            {manage && ws.logoAssetId && <button type="button" className="btn small ghost" onClick={async () => { await ws.api.removeLogo(); ws.reload(); }}>Remove</button>}
          </div></div>
      </div>
      {manage && <button type="button" className="btn primary" onClick={() => save({ name })}>Save branding</button>}
    </Section>
  );
}

function Numbering({ manage }) {
  const [n, setN, save] = useDraft('numbering');
  const example = `${n.prefix || ''}${n.includeYear ? `${new Date().getFullYear()}-` : ''}${'1'.padStart(Number(n.padding) || 1, '0')}`;
  return (
    <Section title="Certificate numbers" sub="Every issued certificate gets the next number in this workspace. Numbers are never reused.">
      <div className="form-grid">
        <label className="field"><span className="field-label">Prefix</span><input value={n.prefix || ''} disabled={!manage} onChange={(e) => setN({ ...n, prefix: e.target.value })} /></label>
        <label className="field"><span className="field-label">Digits</span><input type="number" min={1} max={10} value={n.padding} disabled={!manage}
          onChange={(e) => setN({ ...n, padding: Number(e.target.value) })} /></label>
        <label className="toggle"><input type="checkbox" checked={!!n.includeYear} disabled={!manage} onChange={(e) => setN({ ...n, includeYear: e.target.checked })} /> Include the year</label>
        <p className="muted small" style={{ gridColumn: '1/-1' }}>Next numbers look like <code>{example}</code></p>
      </div>
      {manage && <button type="button" className="btn primary" onClick={() => save()}>Save numbering</button>}
    </Section>
  );
}

function Verification({ manage }) {
  const [v, setV, save] = useDraft('verification');
  const t = (k, label) => <label className="toggle"><input type="checkbox" checked={!!v[k]} disabled={!manage || (k !== 'enabled' && !v.enabled)}
    onChange={(e) => setV({ ...v, [k]: e.target.checked })} /> {label}</label>;
  return (
    <Section title="Public verification" sub="A QR code block on a template links to a public page where anyone can check that a certificate is genuine and not revoked.">
      <div className="form-grid">
        {t('enabled', 'Enable verification pages and QR codes')}
        {t('showRecipientName', 'Show the recipient name')}
        {t('showIssueDate', 'Show the issue date')}
        {t('showTemplateName', 'Show the certificate type (template name)')}
        <p className="muted small" style={{ gridColumn: '1/-1' }}>Other details appear only for template fields marked "Show when verified". E-mail addresses, PDFs and revocation reasons are never shown.</p>
      </div>
      {manage && <button type="button" className="btn primary" onClick={() => save()}>Save verification</button>}
    </Section>
  );
}

const PERMS = [
  ['EDIT', 'Edit templates, brochures, library documents and PDFs'],
  ['PUBLISH', 'Publish templates and brochures; approve library documents'],
  ['ISSUE', 'Issue certificates and manage recipients'],
  ['SHARE', 'Share by link or e-mail (including certificate e-mails)'],
  ['REVOKE', 'Revoke certificates and withdraw share links'],
  ['APPROVE', 'Approve batches before they are issued'],
];

/** Who may do what, per role. Owners always have everything; settings and members stay with owners. */
function Permissions({ manage }) {
  const [p, setP, save] = useDraft('permissions');
  const roles = ['EDITOR', 'ISSUER', 'VIEWER'];
  const toggle = (role, perm, on) => {
    const cur = new Set(p[role] || []);
    if (on) cur.add(perm); else cur.delete(perm);
    setP({ ...p, [role]: [...cur].sort() });
  };
  return (
    <Section title="Permissions" sub="Choose what each role may do. The server enforces these on every request. Owners can do everything, and only owners manage settings, members and API keys.">
      <div className="table-scroll"><table className="table small">
        <thead><tr><th>Permission</th>{roles.map((r) => <th key={r}>{r.toLowerCase()}</th>)}</tr></thead>
        <tbody>{PERMS.map(([perm, label]) => (
          <tr key={perm}><td>{label}</td>{roles.map((r) => (
            <td key={r}><input type="checkbox" aria-label={`${r} ${perm}`} disabled={!manage} checked={(p[r] || []).includes(perm)}
              onChange={(e) => toggle(r, perm, e.target.checked)} /></td>))}</tr>))}</tbody>
      </table></div>
      {manage && <button type="button" className="btn primary" onClick={() => save()}>Save permissions</button>}
    </Section>
  );
}

/** Brand kit: colours, font, tagline, signatories and approved text, reusable in certificates and brochures. */
function BrandKit({ manage }) {
  const ws = useWorkspace();
  const [k, setK, save] = useDraft('brandKit');
  const { data: assets } = useLoad(() => ws.api.assets(), [ws.id]);
  const setList = (name, i, field, v) => setK({ ...k, [name]: k[name].map((x, j) => (j === i ? { ...x, [field]: v } : x)) });
  const add = (name, item) => setK({ ...k, [name]: [...(k[name] || []), item] });
  const remove = (name, i) => setK({ ...k, [name]: k[name].filter((_, j) => j !== i) });
  return (
    <Section title="Brand kit" sub="Shared by certificate templates and brochures. Use it in the editor (Brand panel, signature blocks) or in text as {{brand.copy.key}}, {{brand.tagline}}, {{brand.secondaryColor}}.">
      <div className="form-grid">
        <label className="field"><span className="field-label">Secondary colour</span>
          <input type="color" value={k.secondaryColor || '#c9a227'} disabled={!manage} onChange={(e) => setK({ ...k, secondaryColor: e.target.value })} /></label>
        <label className="field"><span className="field-label">Accent / background colour</span>
          <input type="color" value={k.accentColor || '#f4f1e8'} disabled={!manage} onChange={(e) => setK({ ...k, accentColor: e.target.value })} /></label>
        <label className="field"><span className="field-label">Font family</span>
          <input value={k.fontFamily || ''} placeholder="Georgia, serif" disabled={!manage} onChange={(e) => setK({ ...k, fontFamily: e.target.value })} /></label>
        <label className="field"><span className="field-label">Tagline</span>
          <input value={k.tagline || ''} disabled={!manage} onChange={(e) => setK({ ...k, tagline: e.target.value })} /></label>
      </div>
      <h3>Signatories</h3>
      {(k.signatories || []).map((s, i) => (
        <div key={i} className="form-grid">
          <label className="field"><span className="field-label">Key</span><input value={s.key} placeholder="director" disabled={!manage} onChange={(e) => setList('signatories', i, 'key', e.target.value)} /></label>
          <label className="field"><span className="field-label">Name</span><input value={s.name} disabled={!manage} onChange={(e) => setList('signatories', i, 'name', e.target.value)} /></label>
          <label className="field"><span className="field-label">Title</span><input value={s.title} disabled={!manage} onChange={(e) => setList('signatories', i, 'title', e.target.value)} /></label>
          <label className="field"><span className="field-label">Signature image</span>
            <select value={s.signatureAssetId || ''} disabled={!manage} onChange={(e) => setList('signatories', i, 'signatureAssetId', e.target.value ? Number(e.target.value) : null)}>
              <option value="">None</option>{(assets || []).map((a) => <option key={a.id} value={a.id}>{a.name}</option>)}</select></label>
          {manage && <button type="button" className="icon-btn danger" title="Remove" onClick={() => remove('signatories', i)}><Trash2 size={14} /></button>}
        </div>))}
      {manage && <button type="button" className="btn small" onClick={() => add('signatories', { key: '', name: '', title: '', signatureAssetId: null })}>Add signatory</button>}
      <p className="muted small">Upload signature images in the template editor's image library. Signature blocks can pick a signatory, so a change here applies to everything issued or exported from then on (already-issued PDFs never change).</p>
      <h3>Approved text</h3>
      {(k.copy || []).map((c, i) => (
        <div key={i} className="form-grid">
          <label className="field"><span className="field-label">Key</span><input value={c.key} placeholder="about_us" disabled={!manage} onChange={(e) => setList('copy', i, 'key', e.target.value)} /></label>
          <label className="field"><span className="field-label">Title</span><input value={c.title} disabled={!manage} onChange={(e) => setList('copy', i, 'title', e.target.value)} /></label>
          <label className="field" style={{ gridColumn: '1/-1' }}><span className="field-label">Text</span>
            <textarea rows={3} value={c.text} disabled={!manage} maxLength={3000} onChange={(e) => setList('copy', i, 'text', e.target.value)} /></label>
          {manage && <button type="button" className="icon-btn danger" title="Remove" onClick={() => remove('copy', i)}><Trash2 size={14} /></button>}
        </div>))}
      {manage && <button type="button" className="btn small" onClick={() => add('copy', { key: '', title: '', text: '' })}>Add text block</button>}
      {manage && <div style={{ marginTop: 12 }}><button type="button" className="btn primary" onClick={() => save()}>Save brand kit</button></div>}
    </Section>
  );
}

function Approval({ manage }) {
  const [a, setA, save] = useDraft('approval');
  return (
    <Section title="Batch approval" sub="Require a second person to check a batch before any certificate in it is issued.">
      <label className="toggle"><input type="checkbox" checked={!!a.requireForBatches} disabled={!manage}
        onChange={(e) => setA({ ...a, requireForBatches: e.target.checked })} /> Batches wait for an owner's approval before issuing</label>
      <p className="muted small">Owners are e-mailed when a batch is submitted and review it under History → Batches. The person who submitted a batch cannot approve it,
        so turn this on when the workspace has at least two owners, or issuers who submit and owners who approve. Single certificates are issued straight away.</p>
      {manage && <button type="button" className="btn primary" onClick={() => save()}>Save approval</button>}
    </Section>
  );
}

function Delivery({ manage }) {
  const [d, setD, save] = useDraft('delivery');
  return (
    <Section title="Certificate e-mails" sub="The message sent when a certificate is e-mailed to its recipient. It comes from your organisation name; replies go to the branding e-mail.">
      <div className="stack">
        <label className="field"><span className="field-label">Subject</span>
          <input value={d.subject || ''} disabled={!manage} maxLength={200} onChange={(e) => setD({ ...d, subject: e.target.value })} /></label>
        <label className="field"><span className="field-label">Message</span>
          <textarea rows={7} value={d.message || ''} disabled={!manage} maxLength={4000} onChange={(e) => setD({ ...d, message: e.target.value })} /></label>
        <p className="muted small">Placeholders: <code>{'{{name}}'}</code> <code>{'{{downloadUrl}}'}</code> <code>{'{{certificateNo}}'}</code> <code>{'{{certificateType}}'}</code> <code>{'{{org}}'}</code> <code>{'{{verifyUrl}}'}</code>.
          Lines with the verification link are left out when verification is off.</p>
        <label className="toggle"><input type="checkbox" checked={d.includeLink !== false} disabled={!manage}
          onChange={(e) => setD({ ...d, includeLink: e.target.checked })} /> Include a personal download link (<code>{'{{downloadUrl}}'}</code>), which you can withdraw later</label>
        {d.includeLink !== false && (
          <label className="field"><span className="field-label">Download links expire after</span>
            <select value={d.linkDays ?? 30} disabled={!manage} onChange={(e) => setD({ ...d, linkDays: Number(e.target.value) })}>
              {[[7, '7 days'], [30, '30 days'], [90, '90 days'], [365, '1 year'], [0, 'Never']].map(([v, l]) => <option key={v} value={v}>{l}</option>)}</select></label>)}
        <label className="toggle"><input type="checkbox" checked={!!d.attachPdf} disabled={!manage}
          onChange={(e) => setD({ ...d, attachPdf: e.target.checked })} /> Also attach the PDF (cannot be withdrawn once sent)</label>
      </div>
      {manage && <button type="button" className="btn primary" onClick={() => save()}>Save e-mail</button>}
    </Section>
  );
}

function Members({ manage }) {
  const ws = useWorkspace();
  const { user, refresh } = useAuth();
  const { data, reload } = useLoad(() => ws.api.members(), [ws.id]);
  const [email, setEmail] = useState('');
  const [role, setRole] = useState('EDITOR');
  const [link, setLink] = useState(null);
  const invite = async (e) => {
    e.preventDefault();
    try {
      const r = await ws.api.invite(email, role);
      setLink(r);
      setEmail('');
      reload();
      toast.success(r.emailSent ? `Invitation e-mailed to ${r.email}` : 'Invitation created. Share the link below.');
    } catch (err) { toast.error(errorText(err)); }
  };
  const act = async (fn) => { try { await fn(); reload(); } catch (e) { toast.error(errorText(e)); } };
  if (!data) return <Section title="Team"><Spinner /></Section>;
  return (
    <Section title="Team" sub={ROLES.map((r) => `${r.label}: ${r.hint}`).join(' · ')}>
      <table className="table">
        <thead><tr><th>Name</th><th>E-mail</th><th>Role</th><th /></tr></thead>
        <tbody>{data.members.map((m) => (
          <tr key={m.userId}>
            <td>{m.name}{m.userId === user?.id && <span className="badge">you</span>}</td><td>{m.email}</td>
            <td>{manage ? <select value={m.role} onChange={(e) => act(() => ws.api.setRole(m.userId, e.target.value))} style={{ width: 'auto' }}>
              {ROLES.map((r) => <option key={r.value} value={r.value}>{r.label}</option>)}</select> : m.role.toLowerCase()}</td>
            <td>{(manage || m.userId === user?.id) && <button type="button" className="icon-btn danger" title={m.userId === user?.id ? 'Leave workspace' : 'Remove'}
              onClick={async () => {
                if (!await confirmDialog({ title: 'Remove member', message: m.userId === user?.id ? 'Leave this workspace?' : `Remove ${m.name}?`, confirmText: 'Remove', danger: true })) return;
                await act(() => ws.api.removeMember(m.userId));
                if (m.userId === user?.id) { await refresh(); window.location.assign('/'); }
              }}><Trash2 size={14} /></button>}</td>
          </tr>))}</tbody>
      </table>
      {manage && (
        <>
          <form className="row-actions invite" onSubmit={invite}>
            <input type="email" required placeholder="colleague@example.com" value={email} onChange={(e) => setEmail(e.target.value)} />
            <select value={role} onChange={(e) => setRole(e.target.value)} style={{ width: 'auto' }}>{ROLES.map((r) => <option key={r.value} value={r.value}>{r.label}</option>)}</select>
            <button type="submit" className="btn primary">Invite</button>
          </form>
          {link && <div className="alert ok small">Invitation link for {link.email} (valid 7 days): <code>{link.link}</code>
            <button type="button" className="icon-btn" title="Copy" onClick={() => copy(link.link)}><Copy size={13} /></button></div>}
          {data.invitations?.length > 0 && (
            <>
              <h4>Pending invitations</h4>
              <table className="table small"><tbody>{data.invitations.map((i) => (
                <tr key={i.id}><td>{i.email}</td><td>{i.role.toLowerCase()}</td><td className="muted">expires {fmtDate(i.expiresAt)}</td>
                  <td><button type="button" className="btn small ghost" onClick={() => act(() => ws.api.revokeInvite(i.id))}>Withdraw</button></td></tr>))}</tbody></table>
            </>
          )}
        </>
      )}
    </Section>
  );
}

function ApiKeys() {
  const ws = useWorkspace();
  const { data, reload } = useLoad(() => ws.api.apiKeys(), [ws.id]);
  const [name, setName] = useState('');
  const [role, setRole] = useState('ISSUER');
  const [created, setCreated] = useState(null);
  const create = async (e) => {
    e.preventDefault();
    try { setCreated(await ws.api.createApiKey(name, role)); setName(''); reload(); } catch (err) { toast.error(errorText(err)); }
  };
  return (
    <Section title="API keys" sub={`For other systems (an ERP, an LMS, scripts) to import recipients and issue certificates. Send "Authorization: Bearer <key>". Workspace id: ${ws.id}. See docs/API.md for examples.`}>
      {created && <div className="alert warn small"><KeyRound size={14} /> {created.message} <code className="break">{created.key}</code>
        <button type="button" className="icon-btn" onClick={() => copy(created.key)}><Copy size={13} /></button></div>}
      {data?.length > 0 && (
        <table className="table small"><thead><tr><th>Name</th><th>Key</th><th>Role</th><th>Created</th><th>Last used</th><th /></tr></thead>
          <tbody>{data.map((k) => (
            <tr key={k.id}><td>{k.name}</td><td className="mono">{k.keyPrefix}…</td><td>{k.role.toLowerCase()}</td><td>{fmtDate(k.createdAt)}</td>
              <td>{fmtDate(k.lastUsedAt) || 'never'}</td>
              <td><button type="button" className="btn small ghost" onClick={async () => {
                if (!await confirmDialog({ title: 'Revoke API key', message: `Revoke "${k.name}"? Systems using it stop working immediately.`, confirmText: 'Revoke', danger: true })) return;
                try { await ws.api.revokeApiKey(k.id); reload(); } catch (e) { toast.error(errorText(e)); }
              }}>Revoke</button></td></tr>))}</tbody></table>
      )}
      <form className="row-actions" onSubmit={create}>
        <input required placeholder="Key name, e.g. ERP sync" value={name} onChange={(e) => setName(e.target.value)} />
        <select value={role} onChange={(e) => setRole(e.target.value)} style={{ width: 'auto' }}>
          {ROLES.filter((r) => r.value !== 'OWNER').map((r) => <option key={r.value} value={r.value}>{r.label}</option>)}</select>
        <button type="submit" className="btn">Create key</button>
      </form>
    </Section>
  );
}

function AuditLog() {
  const ws = useWorkspace();
  const { data } = useLoad(() => ws.api.audit(), [ws.id]);
  return (
    <Section title="Activity" sub="Recent publishing, issuing, approvals, e-mails, revocation and membership changes.">
      <a className="btn small" href={ws.api.auditCsvUrl()} style={{ marginBottom: 8 }}><Download size={13} /> Export full activity log (CSV)</a>
      {!data ? <Spinner /> : (
        <div className="table-scroll" style={{ maxHeight: 320 }}>
          <table className="table small"><tbody>{data.map((a, i) => (
            <tr key={i}><td className="nowrap">{fmtDate(a.createdAt)}</td><td>{a.actor || 'system'}</td><td className="mono">{a.action}</td><td>{a.detail}</td></tr>))}</tbody></table>
        </div>
      )}
    </Section>
  );
}
