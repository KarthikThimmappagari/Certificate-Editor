#!/usr/bin/env bash
# Builds the image with Cloud Build and deploys a new Cloud Run revision. Run for every release.
#
#   ./deploy/gcp/deploy.sh            # build + deploy the current commit
#   SMOKE=1 ./deploy/gcp/deploy.sh    # ...then run scripts/smoke.sh against it (needs ALLOW_SIGNUP=true)
#
# Rollback: gcloud run services update-traffic $SERVICE --region $REGION --to-revisions <previous>=100
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$ROOT/deploy/gcp"
[ -f config.env ] || { echo "Create deploy/gcp/config.env from config.env.example first."; exit 1; }
# shellcheck disable=SC1091
source config.env
cd "$ROOT"

say() { printf '\n\033[1m== %s\033[0m\n' "$1"; }
SA="${SERVICE}-run@${PROJECT_ID}.iam.gserviceaccount.com"
TAG="$(git rev-parse --short HEAD)$(git diff --quiet || echo -dirty)"
IMAGE="${REGION}-docker.pkg.dev/${PROJECT_ID}/certeditor/certificate-editor:${TAG}"
CONN="${PROJECT_ID}:${REGION}:${SQL_INSTANCE}"
gcloud config set project "$PROJECT_ID" >/dev/null

say "Building $IMAGE with Cloud Build"
gcloud builds submit --region "$REGION" --tag "$IMAGE" .

URL="${APP_PUBLIC_URL:-}"
if [ -z "$URL" ]; then
  URL=$(gcloud run services describe "$SERVICE" --region "$REGION" --format 'value(status.url)' 2>/dev/null || true)
fi

# "^##^" makes ## the separator, so values may contain commas, spaces, < and >.
ENV="^##^DATABASE_URL=jdbc:postgresql:///${DB_NAME}?cloudSqlInstance=${CONN}&socketFactory=com.google.cloud.sql.postgres.SocketFactory"
ENV+="##DATABASE_USER=${DB_USER}##STORAGE_DRIVER=gcs##GCS_BUCKET=${GCS_BUCKET}##GCS_PROJECT=${PROJECT_ID}"
ENV+="##MAIL_HOST=${MAIL_HOST}##MAIL_PORT=${MAIL_PORT}##MAIL_USERNAME=${MAIL_USERNAME}##MAIL_FROM=${MAIL_FROM}"
ENV+="##COOKIE_SECURE=true##ALLOW_SIGNUP=${ALLOW_SIGNUP}##APP_TIMEZONE=${APP_TIMEZONE}##SESSION_DAYS=${SESSION_DAYS}"
ENV+="##ISSUE_WORKER_THREADS=${ISSUE_WORKER_THREADS}##MAX_BATCH_ROWS=${MAX_BATCH_ROWS}##APP_VERSION=${TAG}"
ENV+="##DOCUMENT_MAX_MB=${DOCUMENT_MAX_MB:-25}##DOCUMENT_MAX_PAGES=${DOCUMENT_MAX_PAGES:-500}##UPLOAD_MAX_MB=$(( ${DOCUMENT_MAX_MB:-25} + 5 ))"
[ -n "$URL" ] && ENV+="##APP_PUBLIC_URL=${URL}"

say "Deploying Cloud Run service $SERVICE"
# One always-on instance with CPU outside requests: batch issuing and e-mail sending run in the
# background after the HTTP request returns. Max one instance while rate limits are in-memory.
gcloud run deploy "$SERVICE" --image "$IMAGE" --region "$REGION" --service-account "$SA" \
  --port 8090 --cpu "$RUN_CPU" --memory "$RUN_MEMORY" --min-instances 1 --max-instances 1 --no-cpu-throttling \
  --timeout 300 --allow-unauthenticated --set-env-vars "$ENV" \
  --set-secrets "DATABASE_PASSWORD=certeditor-db-password:latest,MAIL_PASSWORD=certeditor-mail-password:latest,MAIL_WEBHOOK_SECRET=certeditor-mail-webhook-secret:latest"

if [ -z "$URL" ]; then
  URL=$(gcloud run services describe "$SERVICE" --region "$REGION" --format 'value(status.url)')
  say "First deploy: setting APP_PUBLIC_URL=$URL"
  gcloud run services update "$SERVICE" --region "$REGION" --update-env-vars "APP_PUBLIC_URL=$URL"
fi

say "Health"
curl -fsS "$URL/actuator/health" && echo
if [ "${SMOKE:-0}" = "1" ]; then
  say "Smoke test"
  ./scripts/smoke.sh "$URL"
fi
say "Live at $URL"
