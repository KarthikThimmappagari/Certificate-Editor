# Production on Google Cloud: runbook

This takes Certificate Editor live in an **existing** Google Cloud project, next to an application
that already runs there, without touching that application. Two scripts do the work:
`deploy/gcp/setup.sh` (once) and `deploy/gcp/deploy.sh` (every release).

## Architecture

```
 Browser / QR scan ──HTTPS──▶ Cloud Run "certificate-editor" (1 always-on instance, Spring Boot + React)
                                 │  IAM (Cloud SQL connector, TLS)      │  service account (no keys)
                                 ▼                                      ▼
                       Cloud SQL PostgreSQL 15               Cloud Storage bucket (private)
                       backups + point-in-time recovery      logos, signatures, issued PDFs
                                 ▲
                   Secret Manager: DB password, SMTP password          SMTP provider ──▶ recipients
```

- **Cloud Run** runs the existing `Dockerfile`. It keeps 1 instance always on, with CPU outside
  requests, so batches and e-mails keep processing after the browser request returns. It is capped
  at 1 instance while the rate limits are held in memory.
- **Cloud SQL** connects through the Cloud SQL Java connector (`roles/cloudsql.client`). It needs no
  VPC, public IP allow-list or SSL certificates to manage.
- **Cloud Storage** uses `STORAGE_DRIVER=gcs` (built in) with the runtime service account. The
  bucket is private: files are only served through the app after a workspace-membership check.
- The app has its own e-mail/password sign-in. Production needs **no** Google OAuth client.

## Before you start

| What | Why / where it is used |
|---|---|
| Project ID of the existing project, with billing on | `PROJECT_ID` |
| Your access: **Owner**, or Editor + Project IAM Admin + Secret Manager Admin | the scripts create IAM bindings and secrets |
| Region (e.g. `asia-south1` Mumbai) | `REGION`: Cloud Run, Cloud SQL and the bucket together |
| What the existing app uses: Cloud Run service names, Cloud SQL instances, domains | avoid name clashes; optionally reuse its Cloud SQL instance with a separate database |
| Domain for the app, e.g. `certificates.yourcompany.com`, and access to its DNS | `APP_PUBLIC_URL`, printed in every QR code: **decide before issuing real certificates** |
| SMTP provider: host, port 587, username, password, verified sender address | `MAIL_*`; e.g. SendGrid, Mailgun, Brevo, Amazon SES or Google Workspace SMTP relay |
| Time zone (e.g. `Asia/Kolkata`) | issue and expiry dates |
| Sign-up policy: open, or invite-only after the first owner | `ALLOW_SIGNUP` |
| `gcloud` CLI installed and signed in (`brew install --cask google-cloud-sdk`, `gcloud auth login`), or Cloud Shell | runs the scripts |

Configure the sender domain's SPF and DKIM records as the SMTP provider instructs. Without them,
certificate e-mails land in spam.

## Steps

1. **Configure.** Run `cp deploy/gcp/config.env.example deploy/gcp/config.env` and fill it in. The
   file is git-ignored.
2. **Provision.** Run `./deploy/gcp/setup.sh`. It enables the APIs and creates the Artifact
   Registry repository, service account, bucket, Cloud SQL instance and database, and the secrets.
   It asks for the SMTP password and never writes it to disk. The first run takes about 10
   minutes, and re-running it is safe.
3. **Deploy to the Cloud Run URL first.** Run `SMOKE=1 ./deploy/gcp/deploy.sh`. It builds with
   Cloud Build, deploys, sets `APP_PUBLIC_URL` to the `*.run.app` URL and runs the 36-check smoke
   test. The smoke test creates `smoke-*@example.com` accounts and a "Smoke Test Academy"
   workspace, so run it before real data, or on a separate staging service.
4. **Check by hand.** Sign up, create a workspace and publish a template. Issue one certificate
   with *e-mail to recipient* ticked, sent to your own address. Scan the QR code with a phone on
   mobile data. Run a batch from `samples/batch-participation.xlsx`.
5. **Custom domain.**
   - Regions that support Cloud Run domain mappings (e.g. `us-central1`, `europe-west1`,
     `asia-southeast1`): run
     `gcloud beta run domain-mappings create --service certificate-editor --domain certificates.yourcompany.com --region $REGION`
     and add the DNS records it prints.
   - Other regions, including `asia-south1`: put a global external Application Load Balancer with
     a serverless NEG and a Google-managed certificate in front of the service
     ([guide](https://cloud.google.com/load-balancing/docs/https/setup-global-ext-https-serverless)).

   Then set `APP_PUBLIC_URL=https://certificates.yourcompany.com` in `config.env` and run
   `./deploy/gcp/deploy.sh` again.
6. **Lock down.** After the first owner signs up, set `ALLOW_SIGNUP=false` and redeploy if access
   should be invitation-only.
7. **Delete smoke data.** Remove the smoke workspace and accounts from step 3, or rebuild the
   database before onboarding a customer.

## Document workspace on Cloud Run

- Library PDFs, PDF-tool results and brochure exports go to the same private bucket as certificates.
  Cloud Run accepts requests up to 32 MB, so keep `DOCUMENT_MAX_MB` at 25 (the default) or lower.
- PDF tools run in memory. With the default 1 GiB instance, 25 MB / 500-page files are fine; raise
  `RUN_MEMORY` to 2Gi if people regularly merge several large PDFs.
- Share links use `APP_PUBLIC_URL` (`/s/<token>`), so set the final domain before e-mailing links.
- Provider delivery reports (optional): `setup.sh` stores a random `MAIL_WEBHOOK_SECRET`. Point your
  mail provider's event webhook (or a small relay) at `POST https://<domain>/api/public/mail-events`
  with header `X-Webhook-Secret` and body `{"ref": "<X-CE-Delivery header>", "event": "delivered|bounced|..."}`.
  Providers use their own payload formats, so a mapping step is usually needed. Without it, the app
  still records "submitted to the mail server" and failures.

## Operating it

| Task | How |
|---|---|
| Release | `./deploy/gcp/deploy.sh`. Database migrations (Flyway) run automatically at start-up. |
| Roll back the app | `gcloud run revisions list --service certificate-editor --region $REGION`, then `gcloud run services update-traffic certificate-editor --region $REGION --to-revisions REVISION=100`. Migrations only add columns, so the previous revision still runs. |
| Restore the database | Cloud SQL → Backups (daily, 14 kept) or point-in-time recovery into a new instance; then point `SQL_INSTANCE` at it and redeploy. |
| Restore files | Bucket versioning keeps deleted or overwritten objects; restore with `gcloud storage cp` from a noncurrent version. |
| Logs | Cloud Run → Logs. Failed batch rows and e-mail failures are also shown in the app (History). |
| Alerts (recommended) | Cloud Monitoring uptime check on `/actuator/health`; alert on Cloud SQL CPU and disk above 80%. |
| Rotate the SMTP or DB password | `gcloud secrets versions add …`, then redeploy. For the DB, also run `gcloud sql users set-password`. |

## Cost drivers (check current pricing for your region)

- One always-on Cloud Run instance (1 vCPU, 1 GiB) with instance-based billing.
- Cloud SQL `db-custom-1-3840` with backups. This is the largest line item. `db-f1-micro` is
  cheaper but shared-core and without an SLA, so use it for staging only. Reusing the existing
  app's instance with a separate database avoids a second instance.
- Cloud Storage, Cloud Build minutes, Artifact Registry storage and the load balancer (if used)
  are small at certificate volumes.
- The SMTP provider is billed separately by e-mail volume.

## Data protection checklist (validate per customer)

- Recipient names and e-mails are personal data. Agree the hosting region, the retention period
  and who can export (Settings → Activity export, History → Export CSV) with each customer.
- Public verification shows only what each workspace enables. E-mail addresses, PDFs and
  revocation reasons are never public.
- For minors (schools), consider turning off "Show the recipient name" on verification pages.
