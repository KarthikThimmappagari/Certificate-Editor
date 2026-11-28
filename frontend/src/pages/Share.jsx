import { useEffect, useState } from 'react';
import { useParams } from 'react-router-dom';
import { BadgeCheck, Download, ExternalLink, FileText, Lock, ShieldAlert, ShieldQuestion } from 'lucide-react';
import { authApi } from '../api.js';
import { Spinner } from '../components/ui.jsx';

/**
 * What a recipient sees when they open a share link (no sign-in). Download needs the link to be
 * active; certificate status comes from the verification page, which stays public and separate.
 */
export default function SharePage() {
  const { token } = useParams();
  const [data, setData] = useState(null);
  const [error, setError] = useState(null);
  useEffect(() => {
    authApi.share(token).then(setData).catch((e) => setError({ status: e.status, message: e.message }));
  }, [token]);

  if (error) {
    const gone = error.status === 410;
    return (
      <div className="verify-page"><div className="verify-card revoked">
        {gone ? <Lock size={44} className="muted" /> : <ShieldQuestion size={44} className="muted" />}
        <h1>{gone ? 'This link is no longer active' : 'Link not found'}</h1>
        <p className="muted">{gone ? error.message : 'Check that you copied the whole address, or ask the sender for a new link.'}</p>
      </div></div>
    );
  }
  if (!data) return <div className="verify-page"><Spinner label="Opening…" /></div>;
  const file = (inline) => `/api/public/share/${token}/file${inline ? '?inline=true' : ''}`;
  const cert = data.type === 'CERTIFICATE';
  const status = data.certificateStatus;
  return (
    <div className="verify-page">
      <div className={`verify-card ${!cert || status === 'ISSUED' ? 'valid' : status === 'EXPIRED' ? 'expired' : 'revoked'}`}>
        {data.organization?.hasLogo && <img className="verify-logo" src={`/api/public/share/${token}/logo`} alt="" />}
        <div className="verify-org">{data.organization?.name}</div>
        {cert ? (status === 'ISSUED' ? <BadgeCheck size={44} className="ok-icon" /> : <ShieldAlert size={44} className="bad-icon" />) : <FileText size={44} className="muted" />}
        <h1>{data.title}</h1>
        {cert && <p>{data.recipientName ? <>Issued to <b>{data.recipientName}</b> on {data.issuedOn}</> : <>Issued on {data.issuedOn}</>}</p>}
        {cert && status === 'REVOKED' && <p className="text-error">The issuer has revoked this certificate. It can no longer be downloaded or relied on.</p>}
        {cert && status === 'EXPIRED' && <p>This certificate has expired. You can still download your copy.</p>}
        {!cert && data.description && <p className="muted">{data.description}</p>}
        {!cert && data.pageCount && <p className="muted small">{data.pageCount} page{data.pageCount === 1 ? '' : 's'} · PDF</p>}
        {data.available ? (
          <div className="row-actions" style={{ justifyContent: 'center', margin: '12px 0' }}>
            <a className="btn primary" href={file(false)}><Download size={14} /> Download PDF</a>
            <a className="btn" href={file(true)} target="_blank" rel="noreferrer"><ExternalLink size={14} /> Open</a>
          </div>
        ) : !cert && <p className="text-error">This document is no longer available.</p>}
        {data.expiresAt && <p className="muted small">This link works until {data.expiresAt.slice(0, 10)}.</p>}
        {cert && data.verifyUrl && <p className="small">Anyone can check this certificate at <a href={data.verifyUrl} target="_blank" rel="noreferrer">its verification page</a>.</p>}
        {data.references?.length > 0 && (
          <div className="share-refs">
            <h3>Related</h3>
            <ul>{data.references.map((r) => (
              <li key={r.label + (r.url || r.appPath)}>
                {r.url ? <a href={r.url} target="_blank" rel="noopener noreferrer">{r.label}</a>
                  : <><a href={r.appPath}>{r.label}</a> <span className="muted small"><Lock size={11} /> internal: {data.organization?.name} staff sign in to open</span></>}
              </li>))}</ul>
          </div>)}
      </div>
      <p className="muted small">Shared securely by {data.organization?.name} with Certificate Editor.</p>
    </div>
  );
}
