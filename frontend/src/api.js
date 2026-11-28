// API client. The session is an HttpOnly cookie; every request also sends X-Requested-With, which
// the server requires on state-changing requests (CSRF protection).

export class ApiError extends Error {
  constructor(status, body) {
    super(body?.message || `Request failed (${status})`);
    this.status = status;
    this.code = body?.error;
    this.details = body?.details;
  }
}

async function request(method, path, body, { raw = false, headers = {} } = {}) {
  const isForm = body instanceof FormData;
  const res = await fetch(`/api${path}`, {
    method,
    credentials: 'same-origin',
    headers: {
      'X-Requested-With': 'certificate-editor',
      ...(body === undefined || isForm ? {} : { 'Content-Type': 'application/json' }),
      ...headers,
    },
    body: body === undefined ? undefined : isForm ? body : JSON.stringify(body),
  });
  if (!res.ok) {
    let j = null;
    try { j = await res.json(); } catch { /* not JSON */ }
    const err = new ApiError(res.status, j);
    if (res.status === 401 && !path.startsWith('/auth/')) window.dispatchEvent(new Event('ce:signed-out'));
    throw err;
  }
  if (raw) return res;
  if (res.status === 204) return null;
  return res.json();
}

export const http = {
  get: (p, o) => request('GET', p, undefined, o),
  post: (p, b, o) => request('POST', p, b, o),
  put: (p, b, o) => request('PUT', p, b, o),
  del: (p, o) => request('DELETE', p, undefined, o),
};

export const qs = (params) => {
  const p = new URLSearchParams();
  Object.entries(params).forEach(([k, v]) => { if (v !== undefined && v !== null && v !== '') p.set(k, v); });
  const s = p.toString();
  return s ? `?${s}` : '';
};

/** A fresh idempotency key: kept for one logical request so a retry cannot issue twice. */
export const newKey = () => (crypto.randomUUID ? crypto.randomUUID() : `${Date.now()}-${Math.random().toString(36).slice(2)}`);

export const uploadForm = (file, extra = {}) => {
  const f = new FormData();
  f.append('file', file);
  Object.entries(extra).forEach(([k, v]) => v != null && f.append(k, v));
  return f;
};

/** Workspace-scoped API. */
export const wsApi = (ws) => {
  const b = `/w/${ws}`;
  return {
    workspace: () => http.get(b),
    saveSettings: (s) => http.put(`${b}/settings`, s),
    uploadLogo: (file) => http.post(`${b}/settings/logo`, uploadForm(file)),
    removeLogo: () => http.del(`${b}/settings/logo`),
    members: () => http.get(`${b}/members`),
    invite: (email, role) => http.post(`${b}/invitations`, { email, role }),
    revokeInvite: (id) => http.del(`${b}/invitations/${id}`),
    setRole: (userId, role) => http.put(`${b}/members/${userId}`, { role }),
    removeMember: (userId) => http.del(`${b}/members/${userId}`),
    apiKeys: () => http.get(`${b}/api-keys`),
    createApiKey: (name, role) => http.post(`${b}/api-keys`, { name, role }),
    revokeApiKey: (id) => http.del(`${b}/api-keys/${id}`),
    audit: () => http.get(`${b}/audit`),
    auditCsvUrl: () => `/api${b}/audit/export.csv`,

    assets: () => http.get(`${b}/assets`),
    uploadAsset: (file, name, kind = 'library') => http.post(`${b}/assets`, uploadForm(file, { name, kind })),
    deleteAsset: (id) => http.del(`${b}/assets/${id}`),
    assetUrl: (id) => `/api${b}/assets/${id}/content`,

    starters: (docType) => http.get(`${b}/templates/starters${qs({ docType })}`),
    templates: (docType) => http.get(`${b}/templates${qs({ docType })}`),
    template: (id) => http.get(`${b}/templates/${id}`),
    createTemplate: (input) => http.post(`${b}/templates`, input),
    saveTemplate: (id, draft) => http.put(`${b}/templates/${id}`, draft),
    publish: (id, note) => http.post(`${b}/templates/${id}/publish`, { note }),
    versions: (id) => http.get(`${b}/templates/${id}/versions`),
    restore: (id, no) => http.post(`${b}/templates/${id}/versions/${no}/restore`),
    archive: (id) => http.del(`${b}/templates/${id}`),
    compile: (id, design) => http.post(`${b}/templates/${id}/compile`, { design }),
    previewHtml: async (id, payload) => (await request('POST', `${b}/templates/${id}/preview`, payload, { raw: true })).text(),
    previewPdf: async (id, payload) => (await request('POST', `${b}/templates/${id}/preview?format=pdf`, payload, { raw: true })).blob(),
    previewPublished: async (id, values) => (await request('POST', `${b}/templates/${id}/preview-published`, { values }, { raw: true })).text(),
    previewPublishedPdf: async (id, values) => (await request('POST', `${b}/templates/${id}/preview-published?format=pdf`, { values }, { raw: true })).blob(),
    publishedFields: (id) => http.get(`${b}/templates/${id}/fields`),
    sampleCsvUrl: (id) => `/api${b}/templates/${id}/sample.csv`,

    recipients: (params = {}) => http.get(`${b}/recipients${qs(params)}`),
    createRecipient: (r) => http.post(`${b}/recipients`, r),
    updateRecipient: (id, r) => http.put(`${b}/recipients/${id}`, r),
    deleteRecipient: (id) => http.del(`${b}/recipients/${id}`),
    importRecipients: (rows) => http.post(`${b}/recipients/import`, { rows }),
    parseFile: (file) => http.post(`${b}/files/parse`, uploadForm(file)),

    issue: (templateId, values, recipientId, key, opts = {}) =>
      http.post(`${b}/certificates`, { templateId, values, recipientId, ...opts }, { headers: { 'Idempotency-Key': key } }),
    validateBatch: (templateId, rows) => http.post(`${b}/batches/validate`, { templateId, rows }),
    createJob: (templateId, rows, key, opts = {}) => http.post(`${b}/jobs`, { templateId, rows, ...opts }, { headers: { 'Idempotency-Key': key } }),
    jobRows: (id) => http.get(`${b}/jobs/${id}/rows`),
    approveJob: (id, note) => http.post(`${b}/jobs/${id}/approve`, { note }),
    rejectJob: (id, note) => http.post(`${b}/jobs/${id}/reject`, { note }),
    sendJob: (id) => http.post(`${b}/jobs/${id}/send`),
    jobs: () => http.get(`${b}/jobs`),
    job: (id) => http.get(`${b}/jobs/${id}`),
    retryJob: (id) => http.post(`${b}/jobs/${id}/retry`),
    jobZipUrl: (id) => `/api${b}/jobs/${id}/zip`,
    certificates: (params) => http.get(`${b}/certificates${qs(params)}`),
    certificate: (id) => http.get(`${b}/certificates/${id}`),
    certificatePdfUrl: (id, inline) => `/api${b}/certificates/${id}/pdf${inline ? '?inline=true' : ''}`,
    revoke: (id, reason) => http.post(`${b}/certificates/${id}/revoke`, { reason }),

    library: (params = {}) => http.get(`${b}/library${qs(params)}`),
    documents: (params = {}) => http.get(`${b}/documents${qs(params)}`),
    document: (id) => http.get(`${b}/documents/${id}`),
    uploadDocument: (file, meta = {}) => http.post(`${b}/documents`, uploadForm(file, meta)),
    updateDocument: (id, meta) => http.put(`${b}/documents/${id}`, meta),
    approveDocument: (id) => http.post(`${b}/documents/${id}/approve`),
    archiveDocument: (id, archived = true) => http.post(`${b}/documents/${id}/archive`, { archived }),
    documentFileUrl: (id, inline) => `/api${b}/documents/${id}/file${inline ? '?inline=true' : ''}`,
    pageImageUrl: (id, page, v) => `/api${b}/documents/${id}/pages/${page}.png${v ? `?v=${v}` : ''}`,
    transform: (id, body) => http.post(`${b}/documents/${id}/transform`, body),
    transformPdf: async (id, body) => (await request('POST', `${b}/documents/${id}/transform`, { ...body, save: false }, { raw: true })).blob(),
    merge: (body) => http.post(`${b}/documents/merge`, body),
    split: (id, body) => http.post(`${b}/documents/${id}/split`, body),
    sendDocument: (id, body) => http.post(`${b}/documents/${id}/send`, body),
    documentDeliveries: (id) => http.get(`${b}/documents/${id}/deliveries`),
    retryDelivery: (id) => http.post(`${b}/deliveries/${id}/retry`),
    shares: (targetType, targetId) => http.get(`${b}/shares${qs({ targetType, targetId })}`),
    createShare: (body) => http.post(`${b}/shares`, body),
    revokeShare: (id) => http.post(`${b}/shares/${id}/revoke`),
    links: (ownerType, ownerId) => http.get(`${b}/links${qs({ ownerType, ownerId })}`),
    addLink: (body) => http.post(`${b}/links`, body),
    removeLink: (id) => http.del(`${b}/links/${id}`),
    exportTemplate: (id, body = {}) => http.post(`${b}/templates/${id}/export`, body),
    send: (id, email) => http.post(`${b}/certificates/${id}/send`, { email: email || null }),
    deliveries: (id) => http.get(`${b}/certificates/${id}/deliveries`),
    certificatesCsvUrl: (params) => `/api${b}/certificates/export.csv${qs(params)}`,
  };
};

export const authApi = {
  config: () => http.get('/auth/config'),
  me: () => http.get('/auth/me'),
  login: (email, password) => http.post('/auth/login', { email, password }),
  signup: (body) => http.post('/auth/signup', body),
  logout: () => http.post('/auth/logout'),
  forgot: (email) => http.post('/auth/forgot-password', { email }),
  reset: (token, password) => http.post('/auth/reset-password', { token, password }),
  invitation: (token) => http.get(`/invitations/${token}`),
  acceptInvitation: (token) => http.post(`/invitations/${token}/accept`),
  createWorkspace: (name) => http.post('/workspaces', { name }),
  verify: (code) => http.get(`/public/verify/${code}`),
  share: (token) => http.get(`/public/share/${token}`),
};

/** Opens a blob (PDF preview) in a new tab. */
export function openBlob(blob) {
  const url = URL.createObjectURL(blob);
  window.open(url, '_blank', 'noopener');
  setTimeout(() => URL.revokeObjectURL(url), 60_000);
}
