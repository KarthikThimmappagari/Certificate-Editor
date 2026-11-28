# Run Certificate Editor locally and plan a Google Cloud release

## Local setup with Docker Compose

1. Start Docker Desktop or your Docker engine. In a terminal at the repository root, confirm that Docker and Compose are available, then start the stack.

   ```sh
   docker info
   docker compose version
   docker compose up --build -d
   docker compose logs -f app
   ```

2. Once the app starts, open [Certificate Editor](http://localhost:8090) and sign up. Create a workspace, start a template, publish it, and issue a sample PDF. Try a batch with `samples/batch-participation.xlsx`. View invitation and password-reset messages in [Mailpit](http://localhost:8025).
3. From the repository root in another terminal, check the PostgreSQL and storage health and run the end-to-end smoke test. The script needs Bash, curl and Python 3, creates test accounts, and exercises publishing, single and batch issuing, PDF/ZIP downloads, public verification and revocation.

   ```sh
   curl -fsS http://localhost:8090/actuator/health
   ./scripts/smoke.sh http://localhost:8090
   ```

The local Compose file configures PostgreSQL, SeaweedFS and Mailpit. Start it with the defaults. Use `docker compose ps` and `docker compose logs --tail=100 app db s3 mailpit` to troubleshoot startup. If port 8090 is in use, stop its owner if appropriate, or change the app's host mapping to `18090:8090` and its `APP_PUBLIC_URL` to `http://localhost:18090`. Use the new port in the browser and smoke command. To stop the stack, run `docker compose down`. It preserves the database and storage volumes. Adding `-v` deletes both volumes and their data.

## Local setup without Docker

Install Java 17 and a Vite-compatible Node.js release such as Node 22.12+. Node 20.19.x also matches the repository's build. Run these commands from the repository root.

```sh
(cd frontend && npm ci && npm run build)
(cd backend && ./gradlew bootJar && java -jar build/libs/certificate-editor.jar)
```

Open [Certificate Editor](http://localhost:8090). The app stores its H2 database and files under `backend/data/` because the JAR starts from `backend/`. Reset and invitation links print in the app terminal when SMTP is unconfigured. Use the same health and smoke commands in a second terminal. Press Ctrl+C in the app terminal to stop it.

For frontend hot reload, keep the backend on port 8090 and run `(cd frontend && npm run dev)` from the repository root. Use [Vite on port 5173](http://localhost:5173). It proxies `/api` to port 8090. To run the packaged app on an alternate port, use `PORT=18090 APP_PUBLIC_URL=http://localhost:18090 java -jar build/libs/certificate-editor.jar` from `backend/`.

## Google Cloud Console changes for Cloud Run

> **Scripted path:** [GCP_DEPLOY.md](GCP_DEPLOY.md) automates this with `deploy/gcp/setup.sh` and `deploy/gcp/deploy.sh`, using the built-in Cloud Storage driver (`STORAGE_DRIVER=gcs`) and the Cloud SQL Java connector. The table below explains the underlying Console settings.

This comparison uses the repository's documented production setup as the baseline. It uses Docker Compose, Caddy, PostgreSQL, local or S3-compatible storage, and a GitHub Actions workflow that can deploy over SSH. For a managed Google Cloud release, run the existing Dockerfile as one Cloud Run service. The Spring Boot container serves both the React site and its API.

| Console area | What to configure |
| --- | --- |
| **Project, Billing and APIs** | Choose the production project and region, attach billing, and enable Cloud Run, Cloud SQL Admin and Secret Manager. Enable Cloud Build and Artifact Registry for Google-hosted builds. Cloud SQL and a warm Cloud Run instance add ongoing charges. |
| **Cloud Run** | Deploy the container. Set its port to 8090 to match the Dockerfile, or use Cloud Run's injected `PORT` with the default 8080. Set **instance-based billing** and **one minimum instance** so the scheduled batch worker can process jobs after the HTTP request returns. Start with a maximum of one instance while app rate limits are per instance. Allow public invocation for the sign-in and certificate verification pages. App sessions and workspace roles still govern private pages and APIs. |
| **Cloud SQL for PostgreSQL / VPC network** | Create the database and user, enable backups and point-in-time recovery, and set `DATABASE_URL`, `DATABASE_USER` and `DATABASE_PASSWORD` for the Cloud Run revision. To reuse the existing PostgreSQL JDBC driver, use a private Cloud SQL IP, Cloud Run Direct VPC egress to the same network, and a JDBC TCP URL. Configure TLS for the database connection. The Cloud SQL Java Connector is another option and requires adding its dependency and granting the runtime identity Cloud SQL Client. |
| **Cloud Storage or existing S3 storage** | Keep the existing durable S3-compatible bucket to minimize code changes and configure its `S3_*` variables. To move files to a private Google Cloud Storage bucket, either implement a native Cloud Storage driver using the runtime service account, or validate the existing S3 driver's bucket check, upload, read, and delete against the Cloud Storage XML API with HMAC credentials before choosing interoperability. The code supports `local`, `s3` and `gcs` (native Cloud Storage with the runtime service account). Use durable object storage for logos, signatures and issued PDFs. |
| **Secret Manager and IAM** | Use a dedicated Cloud Run service account. Bind the database password, SMTP password and any S3/HMAC credentials from Secret Manager. Grant the service account Secret Accessor on the referenced secrets and access to the bucket if you use a native Cloud Storage driver. Use Cloud Run environment variables for ordinary settings. |
| **Domain, HTTPS and SMTP** | Use the Cloud Run HTTPS URL for staging. For a production custom domain, configure DNS and an external Application Load Balancer with a Google-managed certificate. Set `APP_PUBLIC_URL` to the public HTTPS origin and `COOKIE_SECURE=true`. Configure a real SMTP provider using `MAIL_*`, typically port 587 with STARTTLS, and verify invitation and reset delivery. |
| **Artifact Registry, Cloud Build and Logs** | Build the existing Dockerfile with Cloud Build and publish to Artifact Registry, or configure GitHub Actions to publish and deploy there. The current SSH deploy job targets a Compose server. Use Cloud Run revisions for application rollback and Cloud Logging for app and worker logs. |
| **Google Auth Platform** | This repository uses email/password and its own session cookies. The deployment needs no OAuth client, consent screen, authorized JavaScript origin or redirect URI. If an existing integration outside this repository already uses Google sign-in, review its authorized production origin and callback only if those URLs change. |

Google references for [deploying from source](https://docs.cloud.google.com/run/docs/deploying-source-code), [Cloud Run settings](https://docs.cloud.google.com/run/docs/configuring), [instance-based billing and minimum instances](https://docs.cloud.google.com/run/docs/configuring/min-instances), [public access](https://docs.cloud.google.com/run/docs/authenticating/public), and [the container runtime](https://docs.cloud.google.com/run/docs/container-contract).

Google references for [Cloud SQL connectivity](https://docs.cloud.google.com/sql/docs/postgres/connect-run), [Cloud Storage XML interoperability](https://docs.cloud.google.com/storage/docs/aws-simple-migration), [Cloud Run secrets](https://docs.cloud.google.com/run/docs/configuring/services/secrets), [custom HTTPS domains](https://docs.cloud.google.com/load-balancing/docs/https/setup-global-ext-https-serverless), and [Google OAuth branding and domain rules](https://developers.google.com/identity/verification/authentication-policy-compliance).

### Release checks

1. If you have live data, move the PostgreSQL database and private files together, preserving object keys. Keep the original public verification domain serving `/v/<code>` or redirect it to the new service. Previously issued PDFs retain the QR URLs embedded at issue time.
2. Check `/actuator/health` on staging, run `scripts/smoke.sh` against staging with signup enabled, and verify that a batch completes after closing the page. Check that a downloaded PDF's QR code opens in a private browsing window and that reset and invite emails contain the expected HTTPS links.
3. After production bootstrap, set `ALLOW_SIGNUP=false` if access should be invitation-only. The smoke script's initial signup requires signup to be enabled, so run that script on staging in an invitation-only deployment.

If you want to keep the current Compose and Caddy deployment, Compute Engine is the closest GCP equivalent. Create a Linux VM with a persistent disk and static IP, configure HTTPS ingress and restrict administrative access, point DNS to the IP, and follow the [existing server deployment instructions](OPERATIONS.md#deploying-to-a-server).
