import { useEffect, useState } from 'react';
import { useParams } from 'react-router-dom';
import { BadgeCheck, ShieldAlert, ShieldQuestion } from 'lucide-react';
import { authApi } from '../api.js';
import { Spinner } from '../components/ui.jsx';

/** Public page opened from a certificate's QR code. No sign-in; shows only what the issuer discloses. */
export default function Verify() {
  const { code } = useParams();
  const [data, setData] = useState(null);
  const [missing, setMissing] = useState(false);
  useEffect(() => {
    if (code === 'PREVIEW') { setMissing(true); return; }
    authApi.verify(code).then(setData).catch(() => setMissing(true));
  }, [code]);

  if (missing) {
    return (
      <div className="verify-page"><div className="verify-card">
        <ShieldQuestion size={44} className="muted" />
        <h1>Certificate not found</h1>
        <p className="muted">{code === 'PREVIEW'
          ? 'This QR code is from a preview. Issued certificates link to their own verification page.'
          : 'We could not find a certificate for this link, or its issuer does not offer online verification. Check the address, or contact the issuing organisation.'}</p>
      </div></div>
    );
  }
  if (!data) return <div className="verify-page"><Spinner label="Checking…" /></div>;
  const valid = data.status === 'ISSUED';
  const expired = data.status === 'EXPIRED';
  return (
    <div className="verify-page">
      <div className={`verify-card ${valid ? 'valid' : expired ? 'expired' : 'revoked'}`}>
        {data.organization?.hasLogo && <img className="verify-logo" src={`/api/public/verify/${code}/logo`} alt="" />}
        <div className="verify-org">{data.organization?.name}</div>
        {valid ? <BadgeCheck size={48} className="ok-icon" /> : <ShieldAlert size={48} className="bad-icon" />}
        <h1>{valid ? 'Valid certificate' : expired ? 'This certificate has expired' : 'This certificate has been revoked'}</h1>
        {expired && <p>It was genuine, and expired on {data.expiresOn}. Ask the holder for a renewed certificate.</p>}
        {!valid && !expired && data.revokedOn && <p>Revoked on {data.revokedOn}. It should no longer be relied on.</p>}
        <dl className="verify-list">
          <dt>Certificate number</dt><dd>{data.certificateNo}</dd>
          {data.recipientName && <><dt>Issued to</dt><dd>{data.recipientName}</dd></>}
          {data.certificateType && <><dt>Certificate</dt><dd>{data.certificateType}</dd></>}
          {data.issuedOn && <><dt>Issued on</dt><dd>{data.issuedOn}</dd></>}
          {data.expiresOn && <><dt>{expired ? 'Expired on' : 'Valid until'}</dt><dd>{data.expiresOn}</dd></>}
          {(data.details || []).map((d) => <span key={d.label} style={{ display: 'contents' }}><dt>{d.label}</dt><dd>{d.value}</dd></span>)}
        </dl>
        {/^https?:\/\//i.test(data.organization?.website || '') && <p className="small"><a href={data.organization.website} rel="noopener noreferrer" target="_blank">{data.organization.website}</a></p>}
      </div>
      <p className="muted small">Verified by Certificate Editor on behalf of the issuing organisation.</p>
    </div>
  );
}
