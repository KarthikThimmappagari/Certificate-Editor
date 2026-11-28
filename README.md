# Certificate Editor

Design certificate templates, issue them one at a time or in batches from a spreadsheet, and let
anyone verify them with a QR code. A standalone product with its own website, accounts,
database and file storage. It does not need the school ERP it was derived from.

**Workflow:** sign up → create a workspace → invite your team → start from a starter template →
add fields, logos, signatures → preview with test data → publish → issue (form, CSV/XLSX or API) →
download PDFs / ZIP → verify publicly → revoke if needed.

## Quick start

```sh
docker compose up --build          # app, PostgreSQL, S3-compatible storage, Mailpit
open http://localhost:8090         # sign up; e-mails (invites, resets) at http://localhost:8025
./scripts/smoke.sh http://localhost:8090
```

Without Docker: `cd frontend && npm ci && npm run build`, then
`cd backend && ./gradlew bootJar && java -jar build/libs/certificate-editor.jar` (H2 database and
files under `./data`). Requires Java 17 and Node 20.19+.

- Local setup and Google Cloud release checklist: [docs/LOCAL_AND_GCP.md](docs/LOCAL_AND_GCP.md)
- Production on Google Cloud (scripts + runbook): [docs/GCP_DEPLOY.md](docs/GCP_DEPLOY.md)
- Deploying, backups, rollback, configuration: [docs/OPERATIONS.md](docs/OPERATIONS.md)
- API with request examples: [docs/API.md](docs/API.md)
- Sample inputs: [samples/](samples) (`batch-participation.csv` has deliberate errors and a duplicate
  to show the review step; `batch-participation.xlsx`, `batch-bonafide.csv`, `recipients.csv`)

## Features

| Area | What it does |
|---|---|
| Accounts | E-mail + password sign-in, password reset by e-mail link, sign-out (server-side session revoked). One account, many workspaces. |
| Workspaces | Owner creates it and invites people by e-mail as **Owner / Editor / Issuer / Viewer**. Owners manage branding, numbering, verification, members and API keys. All data is private to the workspace and checked on the server. |
| Templates | Starters: participation, achievement, course completion (two pages), bonafide, study, transfer, blank. Visual block editor (letterhead, titles, text with fields, field lists, images, signatures, QR, barcode, columns, page breaks), page size/orientation/margins/borders/backgrounds/watermarks, multiple pages, undo/redo, duplicate, draft save, publish with notes, version history and restore. Advanced HTML/CSS mode with the same sanitising. |
| Fields | Per template: key, label, type (text, date, number, dropdown, e-mail, image), required, default, help, "show when verified". The issue form, CSV columns and validation are generated from them. |
| Testing | Test data lives with the draft (never issued). Presets for long values and blank optional fields; live HTML preview and PDF preview marked PREVIEW, with no number assigned. |
| Issuing | Single (manual or from a saved recipient, editable), batch from CSV/XLSX with column mapping, per-row errors, duplicate detection (within the file and against past issues), inline correction, preview of any row, background processing with progress and partial-failure retry, ZIP download. Idempotency keys make every issue request safe to retry. |
| Records | Workspace-scoped sequential numbers (`CERT-2026-00042`, prefix configurable), exact template version, normalised values and the PDF stored at issue; reprints return the original bytes; search by number/name/e-mail/template/status/date. |
| Verification | Optional QR code → public page with valid/expired/revoked status and only the details the workspace discloses. Revocation needs a recorded reason. Scan counts per certificate. |
| Expiry & renewals | Validity in months or an end date per certificate or batch (`{{certificate.expiryDate}}` in templates); "expiring in 30/60/90 days" filter; one-click renew; expired certificates are not flagged as duplicates when re-issued. |
| E-mail delivery | Send a certificate (PDF attached) on issue, per batch, or again to any address; editable subject/message with placeholders; queued in the database, retried with back-off, and every attempt recorded (sent / failed with reason). |
| Approval | Optional per workspace: batches wait in "pending approval" until an owner other than the submitter approves; owners are e-mailed; rejections need a reason. |
| Library | One search over certificate templates, brochures and PDFs (policies, training material, references) with categories, tags and an "approved only" view; PDF versions with approval (the previous approved version is superseded); references (web links or private library documents) on any item. |
| Brand kit | Secondary/accent colours, font, tagline, signatories (with signature images) and approved text blocks; used in templates as `{{brand.*}}`, by signature blocks ("from the brand kit") and by "Apply brand kit" in the editor. |
| Permissions | Owners choose per role who may edit, publish, issue, share, revoke and approve; enforced on the server and recorded in the activity log. |
| Sharing | Revocable links with optional expiry for certificates and documents; a recipient download page (`/s/…`) kept separate from QR verification; e-mail to one person or a whole batch with per-recipient links; delivery attempts, failures and retries (never re-sending what was submitted); provider-confirmed delivery shown separately when the provider reports it. |
| PDF tools | Upload PDFs (type, size, page, damaged and encrypted checks); page previews; reorder, rotate, remove, extract, split, merge; text/image overlays and watermarks drawn on top of existing content. Results are saved as new documents or versions, or downloaded; originals never change. No OCR, text editing inside PDFs, digital signatures or redaction. |
| Brochures | Same visual editor, versions and publishing; starters for an A4 flyer, a two-page company profile and a two-page training handout; QR codes to any web address; export of a published version to the library as PDF, then share it like any document. |
| Exports | Certificates as CSV (any filter; field columns first so renewals can be uploaded again as a batch) and the full activity log as CSV. Formula injection is neutralised. |
| API | Bearer API keys per workspace with a role; same endpoints and validation as the web app. |

## Architecture

```
frontend/   React 19 + Vite web app (served by the backend in production)
backend/    Spring Boot 3.1 / Java 17 API: auth, workspaces, templates, rendering, issuing, jobs
  engine/   Handlebars + openhtmltopdf rendering (from the ERP Report Designer)
  design/   Designer JSON → HTML/CSS compiler (from the ERP Report Designer)
  db/migration/  Flyway SQL (PostgreSQL in production, H2 locally/tests)
deploy/     Production compose with Caddy (automatic HTTPS), backup/restore scripts
scripts/    smoke.sh (end-to-end check of any deployment), gen_starters.py (starter templates)
samples/    Example CSV/XLSX inputs
```

### What came from the ERP Report Designer, and what changed

Reused with small changes: the rendering engine (`TemplateEngine`, `DocumentAssembler` with its
HTML sanitiser, `PdfRenderer`, `PageSpec`, `Words`, `Barcode128`), the `DesignCompiler`, and the
designer UI pieces (`blocks.js`, `tree.js`, `BlockList`, `PropertyPanel`, `PageThemePanel`,
`fields.jsx`, `Preview`, styles).

Replaced, because they were tied to the ERP:

| ERP | Standalone |
|---|---|
| ERP login, school/branch scope (`CurrentUser`, `TenantGuard`) | Own accounts, sessions, workspaces, roles, API keys |
| Student/exam data (`MasterDataService`, `ExamBook`), report types | Template-defined fields + saved recipients |
| `{{school.*}}`, `{{student.*}}` | `{{org.*}}` (workspace branding), `{{yourField}}`, `{{certificate.number/issueDate/verifyUrl}}` |
| ERP file storage (`ErpFiles`) | Private local or S3 storage behind workspace checks |
| `CertificateRegister` (per-branch numbers, MySQL, no PDF kept, TC reprint rewrote parameters) | Immutable certificate records with stored PDF, idempotency keys, revocation, verification codes |
| Script functions (GraalVM), bar charts, data tables over student lists | Dropped (not needed for certificates; removes a heavy runtime) |
| — | New: QR block/helper, PREVIEW mark, batch jobs, CSV/XLSX import, public verification |

Deviations from the ERP stack: PostgreSQL instead of MariaDB (portable SQL also runs on H2 for
local runs/tests), JDBC instead of JPA, no Spring Security (a small session/API-key filter plus
BCrypt from `spring-security-crypto`).

The ERP itself is untouched; the ERP can optionally call this product's API (see docs/API.md).

## Tests

```sh
cd backend && ./gradlew test     # acceptance flow + parser tests (H2, local files, real PDFs)
./scripts/smoke.sh <url>         # against a running deployment
```

`AcceptanceFlowTest` covers: owner signup, workspace, invitations (editor, issuer), CSRF, sign-out,
password reset; editor custom field, preview (HTML/PDF, no number recorded), stale-save conflict,
publish, draft changes not affecting the live version; field validation errors, idempotent single
issue, PDF text contains values/branding/number; batch with invalid rows and duplicates, correction,
idempotent job, ZIP; public verification, disclosure settings, role-checked revocation; isolation
between workspaces (pages, files, ids) and API keys (cross-workspace, roles, invalid keys); version
restore; last-owner protection.
