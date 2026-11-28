# Certificate Editor API

The web app and the API are the same server and use the same endpoints, validation and issuing
rules. Anything the web app can do, an API key with the right role can do.

## Authentication

Create a key in **Settings → API keys** (owners only). A key belongs to one workspace and has a
role: `EDITOR`, `ISSUER` or `VIEWER`. Send it as a bearer token:

```sh
export CE=https://certificates.example.com      # your site
export WS=1                                     # workspace id (shown in Settings → API keys)
export KEY=ce_xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx

curl -H "Authorization: Bearer $KEY" "$CE/api/w/$WS/templates"
```

A key used on another workspace gets `404`; a key without the permission gets `403`.

## Errors

Every error has the same shape. `422` means the input was checked and refused; nothing was saved
or issued.

```json
{ "error": "validation_failed",
  "message": "Some values need attention. Nothing was issued.",
  "details": { "fields": { "eventDate": "Event date: '31-02-2026' is not a date. Use YYYY-MM-DD, e.g. 2026-03-31 (DD-MM-YYYY also works)." } } }
```

| Status | Meaning |
|---|---|
| 400 | Malformed request (bad JSON, missing `templateId`, bad `Idempotency-Key`) |
| 401 | Missing or invalid API key |
| 403 | The key's role does not allow this |
| 404 | Not found in this workspace |
| 409 | Conflict: template not published, key reused for different data, already revoked |
| 422 | Validation failed (`details` says what and where) |
| 429 | Too many attempts (sign-in, verification) |

## Templates and their fields

```sh
curl -H "Authorization: Bearer $KEY" "$CE/api/w/$WS/templates"
```

Only templates with a `publishedVersion` can issue. A template's inputs (keys, types, required,
choices) are the published version's fields. Get them, and download a CSV with matching columns:

```sh
# fields of the published version: key, label, type, required, defaultValue, options
curl -H "Authorization: Bearer $KEY" "$CE/api/w/$WS/templates/3/fields"

curl -H "Authorization: Bearer $KEY" -o sample.csv "$CE/api/w/$WS/templates/3/sample.csv"
```

Value formats: dates `YYYY-MM-DD` (also `DD-MM-YYYY`, `DD/MM/YYYY`, `14 Aug 2026`); numbers as plain
decimals; dropdowns one of the choices (case-insensitive); image fields the name of an image in
the workspace's image library, or `asset:<id>` from an upload (`POST /api/w/$WS/assets` with
`kind=upload`). Unknown keys are ignored. Defaults fill blank values.

## Recipients

Import or update saved recipients. Rows with an existing `externalRef` (or, without one, `email`)
update that recipient. All rows are validated first; if any is invalid nothing is imported and
`details.rows` lists `{row, errors}` (1-based).

```sh
curl -X POST -H "Authorization: Bearer $KEY" -H "Content-Type: application/json" "$CE/api/w/$WS/recipients/import" -d '{
  "rows": [
    {"name": "Priya Nair", "email": "priya@example.com", "externalRef": "ADM-2019-0412",
     "data": {"className": "Class X", "parentName": "Suresh Nair"}},
    {"name": "Rahul Verma", "externalRef": "ADM-2016-0098"}
  ]}'
# -> {"created": 2, "updated": 0}

curl -H "Authorization: Bearer $KEY" "$CE/api/w/$WS/recipients?q=priya"
```

`data` keys that match a template field key pre-fill that field in the web form.

## Issue one certificate

Always send an `Idempotency-Key` (any unique string up to 100 characters, e.g. a UUID, or your own
record id). Repeating the request with the same key returns the certificate issued the first time
(`200`, header `Idempotent-Replayed: true`) instead of issuing another one (`201`).

```sh
curl -X POST "$CE/api/w/$WS/certificates" \
  -H "Authorization: Bearer $KEY" -H "Content-Type: application/json" \
  -H "Idempotency-Key: erp-student-412-bonafide-2026-11-28" \
  -d '{
    "templateId": 3,
    "recipientId": 17,
    "values": {
      "recipientName": "Priya Nair", "relation": "Daughter", "parentName": "Suresh Nair",
      "enrolmentNo": "ADM-2019-0412", "className": "Class X", "academicYear": "2026-27",
      "purpose": "Scholarship application"
    }}'
```

```json
{ "id": 42, "certificateNo": "CERT-2026-00042", "status": "ISSUED", "templateName": "Bonafide Certificate",
  "templateVersion": 2, "recipientName": "Priya Nair", "values": { "...": "normalised values" },
  "issuedAt": "2026-11-28T09:12:44Z", "verifyUrl": "https://certificates.example.com/v/K7Q2M9XW4RT8HB3D",
  "pdfSha256": "…" }
```

`recipientId` is optional (links the certificate to a saved recipient).

## Issue a batch

1. Optional: check rows first. Nothing is issued; each row comes back with `errors`, and possible
   duplicates are flagged (`duplicateOfRow`, `samePersonAsRow`, `alreadyIssuedAs`).

```sh
curl -X POST -H "Authorization: Bearer $KEY" -H "Content-Type: application/json" "$CE/api/w/$WS/batches/validate" \
  -d '{"templateId": 5, "rows": [
        {"recipientName": "Ana Lima", "eventName": "Science Fair", "eventDate": "2026-08-14"},
        {"recipientName": "", "eventName": "Science Fair", "eventDate": "31/02/2026"}]}'
```

2. Create the job. Every row must be valid, otherwise `422` with `details.rows` and nothing is
   queued. Send an `Idempotency-Key`: repeating it returns the same job.

```sh
curl -X POST -H "Authorization: Bearer $KEY" -H "Content-Type: application/json" \
  -H "Idempotency-Key: science-fair-2026-batch-1" "$CE/api/w/$WS/jobs" \
  -d '{"templateId": 5, "rows": [
        {"values": {"recipientName": "Ana Lima", "eventName": "Science Fair", "eventDate": "2026-08-14"}},
        {"values": {"recipientName": "Chen Wei", "eventName": "Science Fair", "eventDate": "2026-08-14"}, "recipientId": 9}]}'
# -> 202 {"id": 7, "status": "QUEUED", "total": 2, ...}
```

3. Poll until `status` is `COMPLETED` or `COMPLETED_WITH_ERRORS`, then download.

```sh
curl -H "Authorization: Bearer $KEY" "$CE/api/w/$WS/jobs/7"          # succeeded, failed, errors[]
curl -H "Authorization: Bearer $KEY" -o batch-7.zip "$CE/api/w/$WS/jobs/7/zip"
curl -X POST -H "Authorization: Bearer $KEY" "$CE/api/w/$WS/jobs/7/retry"   # re-run failed rows only
```

Rows that fail while issuing (rare: e.g. an image removed meanwhile) are listed in `errors`; the
others are issued. A retried row never issues twice.

## Find, download, revoke

```sh
curl -H "Authorization: Bearer $KEY" "$CE/api/w/$WS/certificates?q=priya&status=ISSUED&from=2026-11-01&to=2026-11-30&templateId=3"
curl -H "Authorization: Bearer $KEY" -o CERT-2026-00042.pdf "$CE/api/w/$WS/certificates/42/pdf"   # the original PDF, byte for byte
curl -X POST -H "Authorization: Bearer $KEY" -H "Content-Type: application/json" \
  -d '{"reason": "Issued with a wrong date"}' "$CE/api/w/$WS/certificates/42/revoke"
```

## Expiry, e-mail delivery and renewals

```sh
# Valid for 12 months (or "expiresOn": "2027-11-30"), and e-mailed to the recipient's address field.
curl -X POST -H "Authorization: Bearer $KEY" -H "Content-Type: application/json" -H "Idempotency-Key: $(uuidgen)" \
  -d '{"templateId": 3, "values": {...}, "validityMonths": 12, "sendEmail": true}' "$CE/api/w/$WS/certificates"
# Batches take the same options: {"templateId": 3, "rows": [...], "validityMonths": 12, "sendEmail": true}

curl -X POST -H "Authorization: Bearer $KEY" -H "Content-Type: application/json" \
  -d '{"email": "hr@example.com"}' "$CE/api/w/$WS/certificates/42/send"      # (re)send; omit email for the recipient's
curl -H "Authorization: Bearer $KEY" "$CE/api/w/$WS/certificates/42/deliveries"  # QUEUED, SENT, FAILED (with reason) or LOGGED
curl -X POST -H "Authorization: Bearer $KEY" "$CE/api/w/$WS/jobs/7/send"         # e-mail every unsent certificate of a batch

# Renewals due in the next 60 days, as CSV whose first columns match the template's batch file.
curl -H "Authorization: Bearer $KEY" -o renewals.csv "$CE/api/w/$WS/certificates/export.csv?templateId=3&expiringWithinDays=60"
```

`status` filters accept `ISSUED` (valid), `EXPIRED` and `REVOKED`. An expired certificate keeps its
record and PDF; the verification page shows it as expired. Failed e-mails are retried three times
with back-off. `LOGGED` means SMTP is not configured and the message went to the server log.

## Batch approval

With Settings → Batch approval on, `POST /jobs` returns `status: "PENDING_APPROVAL"` and owners are
e-mailed. Nothing is issued until an owner (not the submitter) approves:

```sh
curl -H "Authorization: Bearer $KEY" "$CE/api/w/$WS/jobs/7/rows"                       # what will be issued
curl -X POST -H "Content-Type: application/json" -d '{"note": "Checked"}' .../jobs/7/approve   # owner, web session
curl -X POST -H "Content-Type: application/json" -d '{"note": "Wrong date"}' .../jobs/7/reject # reason required
```

## Public verification (no key)

```sh
curl "$CE/api/public/verify/K7Q2M9XW4RT8HB3D"
# {"status":"ISSUED","certificateNo":"CERT-2026-00042","organization":{"name":"…"},"recipientName":"Priya Nair",
#  "issuedOn":"2026-11-28","certificateType":"Bonafide Certificate","details":[{"label":"Class / course","value":"Class X"}]}
# "status" is ISSUED, EXPIRED or REVOKED; "expiresOn" is present when the certificate expires.
```

What is shown is controlled in Settings → Public verification and by each field's "Show when
verified" flag. When verification is off, this returns `404`.

## Library, PDF tools and sharing

```sh
# Library: templates, brochures and PDFs; approved versions only unless approved=false
curl -H "Authorization: Bearer $KEY" "$CE/api/w/$WS/library?q=handbook&type=document&category=policy"
# Upload a PDF (or a new version of one: -F newVersionOf=12), approve it
curl -H "Authorization: Bearer $KEY" -F file=@handbook.pdf -F category=policy -F tags="safety, hr" "$CE/api/w/$WS/documents"
curl -X POST -H "Authorization: Bearer $KEY" "$CE/api/w/$WS/documents/12/approve"
# PDF tools: keep/reorder/rotate pages, watermark, overlays; save:true stores a new document (source kept)
curl -X POST -H "Authorization: Bearer $KEY" -H "Content-Type: application/json" "$CE/api/w/$WS/documents/12/transform" -d '{
  "pages": [{"page": 3}, {"page": 1, "rotate": 90}],
  "watermark": {"text": "INTERNAL", "opacity": 0.15},
  "overlays": [{"type": "text", "pages": "all", "text": "Controlled copy", "xMm": 10, "yMm": 8, "size": 9},
               {"type": "image", "pages": "first", "assetId": 4, "xMm": 170, "yMm": 5, "widthMm": 20}],
  "save": true, "title": "Handbook extract"}'          # "asNewVersion": true adds a version instead
curl -X POST ... "$CE/api/w/$WS/documents/12/split" -d '{"ranges": ["1-3", "4-9"]}'
curl -X POST ... "$CE/api/w/$WS/documents/merge" -d '{"documentIds": [12, 15], "title": "Induction pack", "save": true}'
curl -H "Authorization: Bearer $KEY" -o p1.png "$CE/api/w/$WS/documents/12/pages/1.png?scale=1"

# Share a certificate or document by link (the URL is returned once), or e-mail a document
curl -X POST ... "$CE/api/w/$WS/shares" -d '{"targetType": "CERTIFICATE", "targetId": 42, "expiresInDays": 30, "label": "HR file"}'
curl -X POST ... "$CE/api/w/$WS/shares/7/revoke"
curl -X POST ... "$CE/api/w/$WS/documents/12/send" -d '{"email": "client@example.com", "name": "Priya", "note": "As discussed", "expiresInDays": 14}'
curl -X POST ... "$CE/api/w/$WS/deliveries/31/retry"     # only FAILED, never re-sends what was submitted

# Brochures: templates with docType BROCHURE; export the published version into the library
curl -X POST ... "$CE/api/w/$WS/templates" -d '{"starter": "brochure-flyer", "name": "Spring flyer"}'
curl -X POST ... "$CE/api/w/$WS/templates/9/export" -d '{}'
curl -X POST ... "$CE/api/w/$WS/links" -d '{"ownerType": "TEMPLATE", "ownerId": 9, "label": "Course page", "url": "https://..."}'
```

Recipients open `https://<domain>/s/<token>` (no sign-in). The public API behind it is
`GET /api/public/share/{token}` (title, issuer, status; never the e-mail) and
`GET /api/public/share/{token}/file`. Expired or withdrawn links, revoked certificates and archived
documents answer `410` with a reason (`expired`, `revoked`, `certificate_revoked`, `unavailable`).
QR verification (`/api/public/verify/{code}`) is separate and never returns the file.

Mail provider reports (enabled by `MAIL_WEBHOOK_SECRET`): `POST /api/public/mail-events` with header
`X-Webhook-Secret` and `{"ref": "<X-CE-Delivery header>", "event": "delivered|bounced|dropped|deferred|complained|opened"}`.

## Permissions

Owners set per role in Settings → Permissions: `EDIT`, `PUBLISH`, `ISSUE`, `SHARE`, `REVOKE`, `APPROVE`
(`VIEW` always; `MANAGE` stays with owners). API keys use the same matrix for their role. Defaults:
editor = edit, publish, share; issuer = issue, share, revoke; viewer = view.

## Endpoint list

| Method | Path | Role |
|---|---|---|
| GET | `/api/w/{ws}/templates`, `/templates/{id}`, `/templates/{id}/fields`, `/templates/{id}/versions`, `/templates/{id}/sample.csv` | any |
| POST | `/api/w/{ws}/templates` (`starter`, `duplicateOf`, `name`), `/templates/{id}/publish`, `/templates/{id}/versions/{n}/restore`, `/templates/{id}/preview?format=html\|pdf` | editor |
| PUT | `/api/w/{ws}/templates/{id}` (draft) | editor |
| POST | `/api/w/{ws}/templates/{id}/preview-published?format=html\|pdf` | any |
| GET/POST/PUT/DELETE | `/api/w/{ws}/recipients[/{id}]`, POST `/recipients/import`, POST `/files/parse` (CSV/XLSX → rows) | issuer (GET: any) |
| POST | `/api/w/{ws}/certificates`, `/batches/validate`, `/jobs`, `/jobs/{id}/retry` | issuer |
| POST | `/api/w/{ws}/certificates/{id}/revoke` | issuer, owner |
| POST | `/api/w/{ws}/certificates/{id}/send`, `/jobs/{id}/send` | issuer |
| POST | `/api/w/{ws}/jobs/{id}/approve`, `/jobs/{id}/reject` | owner (not the submitter, for approve) |
| GET | `/api/w/{ws}/certificates[/{id}[/pdf\|/deliveries]]`, `/certificates/export.csv`, `/jobs[/{id}[/zip\|/rows]]` | any |
| GET | `/api/w/{ws}/audit/export.csv` | owner |
| GET | `/api/w/{ws}/library`, `/documents[/{id}[/file\|/pages/{n}.png\|/deliveries]]`, `/shares`, `/links` | any |
| POST/PUT | `/api/w/{ws}/documents` (upload), `/documents/{id}` (details), `/documents/{id}/archive`, `/documents/{id}/transform\|split`, `/documents/merge`, `/links`, `/templates/{id}/export` | EDIT |
| POST | `/api/w/{ws}/documents/{id}/approve`, `/templates/{id}/publish` | PUBLISH |
| POST | `/api/w/{ws}/shares`, `/documents/{id}/send`, `/deliveries/{id}/retry`, `/certificates/{id}/send`, `/jobs/{id}/send` | SHARE |
| POST | `/api/w/{ws}/shares/{id}/revoke` | SHARE or REVOKE |
| GET | `/api/public/share/{token}[/file\|/logo]` | public (token) |
| GET/POST/DELETE | `/api/w/{ws}/assets[/{id}[/content]]` | editor (upload kind=upload: issuer) |
| GET | `/api/public/verify/{code}` | public |

Members, invitations, settings and API keys are managed by people (owners) in the web app.

## Connecting the ERP (optional)

The product does not need an ERP. To issue from the school ERP, create an `ISSUER` key and have the
ERP call `POST /recipients/import` with `externalRef` = admission number, then
`POST /certificates` with `Idempotency-Key` = `<admission no>-<template>-<date>` so a retried call
from the ERP never produces a second certificate.
