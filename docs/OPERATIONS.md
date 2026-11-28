# Operating Certificate Editor

## What runs

One container image (`Dockerfile`) holds the API and the web app. It needs:

| Piece | Production | Local / tests |
|---|---|---|
| Database | PostgreSQL 14+ (`DATABASE_URL=jdbc:postgresql://…`) | H2 file in `./data` (default) |
| File storage (logos, images, issued PDFs) | S3 or any S3-compatible store (`STORAGE_DRIVER=s3`), or a backed-up volume (`local`) | `./data/files` |
| E-mail (password reset, invitations) | any SMTP server (`MAIL_HOST`…) | Mailpit in compose, or links in the log |
| HTTPS | Caddy (automatic Let's Encrypt) in `deploy/` or your load balancer | plain HTTP |

Schema changes are Flyway migrations in `backend/src/main/resources/db/migration`, applied
automatically at start-up. Health: `GET /actuator/health` (`/actuator/health/readiness` for probes).
All settings are environment variables; see `.env.example`.

## Local setup

```sh
# Option A: everything in Docker (PostgreSQL, SeaweedFS, Mailpit)
docker compose up --build
open http://localhost:8090            # app
open http://localhost:8025            # caught e-mails (reset and invitation links)

# Option B: no Docker (H2 + local files)
cd frontend && npm ci && npm run build && cd ..
cd backend && ./gradlew bootJar && java -jar build/libs/certificate-editor.jar
# For front-end work with hot reload, run from the repo root in another terminal:
# cd frontend && npm run dev  (http://localhost:5173, proxies /api)

# From the repo root, in another terminal:
./scripts/smoke.sh http://localhost:8090   # end-to-end check of the main workflow
```

Sign up, create a workspace, and pick a starter template. Sample files are in `samples/`.

## Deploying to a server

Requirements: a Linux server with Docker, a domain whose DNS A/AAAA record points at it, ports 80
and 443 open, and (recommended) an S3 bucket with versioning on.

```sh
# 1. Build and publish the image (CI does this on every v* tag: ghcr.io/<owner>/<repo>:<version>)
docker build -t ghcr.io/your-org/certificate-editor:1.0.0 . && docker push ghcr.io/your-org/certificate-editor:1.0.0

# 2. On the server
git clone <this repo> /opt/certificate-editor && cd /opt/certificate-editor/deploy
cp ../.env.example .env && chmod 600 .env     # fill in domain, image tag, DB password, S3, SMTP
docker compose -f docker-compose.prod.yml --env-file .env up -d
docker compose -f docker-compose.prod.yml logs -f app   # wait for "Started Application"

# 3. Check it
curl -fs https://certificates.example.com/actuator/health
../scripts/smoke.sh https://certificates.example.com    # creates throwaway smoke-*@example.com accounts
```

After the first owner has signed up you can set `ALLOW_SIGNUP=false` so new accounts only come
through invitations.

### Automated deploys

`.github/workflows/ci.yml` runs the tests, builds the web app and the jar, runs the smoke test
against the packaged app, and builds the image (pushed to GHCR on `main` and tags). For a `v*` tag
it can also deploy: add repository secrets `DEPLOY_HOST`, `DEPLOY_USER`, `DEPLOY_SSH_KEY`,
`DEPLOY_PATH` (default `/opt/certificate-editor/deploy`) and `APP_PUBLIC_URL`, and a `production`
environment. The job backs up, sets `APP_IMAGE` to the new tag, pulls, restarts and checks health.

Other hosts (Render, Fly.io, Railway, ECS, Kubernetes): run the same image with the variables from
`.env.example`, a managed PostgreSQL and an S3 bucket. Use one app instance per database unless
you put a shared rate limiter in front; batch jobs are already safe to run on several instances.

## Backups

What must be backed up: the PostgreSQL database and the file storage. Issued PDFs are written once
and never changed.

- **Database**: `deploy/backup.sh /var/backups/certeditor` writes a `pg_dump` (custom format).
  Schedule it nightly and copy the output off the server:
  `0 2 * * * cd /opt/certificate-editor/deploy && ./backup.sh /var/backups/certeditor && rclone copy /var/backups/certeditor remote:certeditor-backups`
  A managed PostgreSQL's point-in-time recovery is better still.
- **Files with `STORAGE_DRIVER=s3`**: turn on bucket versioning (and a lifecycle rule for old
  versions); optionally replicate to a second region.
- **Files with `STORAGE_DRIVER=local`**: `backup.sh` also archives the file volume.

Restore drill (do it once before going live): `deploy/restore.sh backups/db-<stamp>.dump [backups/files-<stamp>.tar.gz]`,
then run the smoke test.

## Rollback

1. Set `APP_IMAGE` in `deploy/.env` back to the previous tag and run
   `docker compose -f docker-compose.prod.yml --env-file .env up -d`.
2. Migrations are written to only add (new tables or nullable columns), so the previous version runs on the
   newer schema. If a release notes a migration that is not backward compatible, roll back by
   restoring the database backup the deploy job took just before upgrading (`restore.sh`), then
   start the previous image.
3. Run `scripts/smoke.sh` against the site.

Issued certificates are not affected by rollbacks: their PDF, values and template version are
stored, and reprints return the stored PDF.

## Security notes

- Passwords are BCrypt-hashed; sessions are random tokens in an HttpOnly, SameSite=Lax cookie
  (Secure with `COOKIE_SECURE=true`), stored hashed and deleted on sign-out and password reset.
  Changing requests also require an `X-Requested-With` header (CSRF).
- API keys, reset and invitation tokens are stored only as SHA-256 hashes.
- Every workspace endpoint checks membership and role on the server; other workspaces' ids return
  404. Files are served only through those checks, never by public URL.
- Template output is sanitised (no scripts, event handlers, frames or external resources) and the
  PDF renderer loads only inline `data:image/` resources, so templates cannot fetch URLs.
- Sign-in, password reset and verification lookups are rate-limited per instance.
- Share links are random 256-bit tokens stored only as SHA-256 hashes; they expire and can be
  withdrawn. A token is kept in plain text only until its e-mail has been sent. Downloading needs
  an active link or workspace access; the public QR page never serves the file.
- Library PDFs are checked on the server (PDF signature, PDFBox parse, encryption, size and page
  limits). Stored files are never modified: PDF tools and brochure exports always write new files.
- Permissions per role (Settings → Permissions) are enforced on the server for every request;
  `MANAGE` (settings, members, API keys) stays with owners.

## Document workspace settings

| Variable | Default | Purpose |
|---|---|---|
| `DOCUMENT_MAX_MB` | 25 | Largest PDF accepted into the library (uploads and tool results) |
| `DOCUMENT_MAX_PAGES` | 500 | Most pages per library PDF (and per merge result) |
| `UPLOAD_MAX_MB` | 30 | Largest multipart request; keep it at or above `DOCUMENT_MAX_MB` |
| `MAIL_WEBHOOK_SECRET` | empty | Enables `POST /api/public/mail-events` for provider delivery/bounce reports |

Watermarks and overlays use Helvetica for Latin text and DejaVu Sans (installed in the Docker image)
for other scripts. In-app settings (brand kit, permissions, e-mail link expiry) live in each
workspace's Settings page and need no server configuration.
