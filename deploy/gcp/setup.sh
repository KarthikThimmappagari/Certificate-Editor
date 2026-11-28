#!/usr/bin/env bash
# One-time provisioning of Certificate Editor on Google Cloud. Safe to re-run: every step checks
# whether its resource exists first and leaves existing resources alone.
#
#   cp deploy/gcp/config.env.example deploy/gcp/config.env   # fill it in
#   ./deploy/gcp/setup.sh
#
# Creates: APIs, an Artifact Registry repository, a runtime service account with least-privilege
# roles, a private Cloud Storage bucket, a Cloud SQL PostgreSQL instance (backups + point-in-time
# recovery) with a database and user, and Secret Manager secrets for the DB and SMTP passwords.
set -euo pipefail
cd "$(dirname "$0")"
[ -f config.env ] || { echo "Create deploy/gcp/config.env from config.env.example first."; exit 1; }
# shellcheck disable=SC1091
source config.env

say() { printf '\n\033[1m== %s\033[0m\n' "$1"; }
SA="${SERVICE}-run@${PROJECT_ID}.iam.gserviceaccount.com"
REPO=certeditor

say "Project $PROJECT_ID ($REGION)"
gcloud config set project "$PROJECT_ID" >/dev/null
gcloud projects describe "$PROJECT_ID" --format='value(projectId)' >/dev/null

say "Enabling APIs"
gcloud services enable run.googleapis.com sqladmin.googleapis.com secretmanager.googleapis.com \
  artifactregistry.googleapis.com cloudbuild.googleapis.com storage.googleapis.com iam.googleapis.com

say "Artifact Registry repository '$REPO'"
gcloud artifacts repositories describe "$REPO" --location "$REGION" >/dev/null 2>&1 \
  || gcloud artifacts repositories create "$REPO" --repository-format=docker --location "$REGION" \
       --description "Certificate Editor images"

say "Cloud Build permissions"
# Newer projects run builds as the Compute Engine default service account; let it build and push.
PROJECT_NUMBER=$(gcloud projects describe "$PROJECT_ID" --format='value(projectNumber)')
gcloud projects add-iam-policy-binding "$PROJECT_ID" --member "serviceAccount:${PROJECT_NUMBER}-compute@developer.gserviceaccount.com" \
  --role roles/cloudbuild.builds.builder --condition=None >/dev/null

say "Runtime service account $SA"
gcloud iam service-accounts describe "$SA" >/dev/null 2>&1 \
  || gcloud iam service-accounts create "${SERVICE}-run" --display-name "Certificate Editor (Cloud Run)"
gcloud projects add-iam-policy-binding "$PROJECT_ID" --member "serviceAccount:$SA" --role roles/cloudsql.client --condition=None >/dev/null

say "Private bucket gs://$GCS_BUCKET"
gcloud storage buckets describe "gs://$GCS_BUCKET" >/dev/null 2>&1 \
  || gcloud storage buckets create "gs://$GCS_BUCKET" --location "$REGION" --uniform-bucket-level-access --public-access-prevention
# Keep overwritten or deleted files recoverable (the app never overwrites an issued PDF).
gcloud storage buckets update "gs://$GCS_BUCKET" --versioning >/dev/null
gcloud storage buckets add-iam-policy-binding "gs://$GCS_BUCKET" --member "serviceAccount:$SA" --role roles/storage.objectAdmin >/dev/null

say "Cloud SQL instance $SQL_INSTANCE (this can take 10 minutes the first time)"
if ! gcloud sql instances describe "$SQL_INSTANCE" >/dev/null 2>&1; then
  gcloud sql instances create "$SQL_INSTANCE" --database-version POSTGRES_15 --edition ENTERPRISE --tier "$SQL_TIER" \
    --region "$REGION" --storage-auto-increase --backup-start-time 20:30 --enable-point-in-time-recovery \
    --retained-backups-count 14 --deletion-protection
fi
gcloud sql databases describe "$DB_NAME" --instance "$SQL_INSTANCE" >/dev/null 2>&1 \
  || gcloud sql databases create "$DB_NAME" --instance "$SQL_INSTANCE"

say "Database user and password secret"
if ! gcloud secrets describe certeditor-db-password >/dev/null 2>&1; then
  PW=$(openssl rand -base64 36 | tr -d '/+=\n' | cut -c1-40)
  printf '%s' "$PW" | gcloud secrets create certeditor-db-password --replication-policy automatic --data-file=-
  if gcloud sql users list --instance "$SQL_INSTANCE" --format='value(name)' | grep -qx "$DB_USER"; then
    gcloud sql users set-password "$DB_USER" --instance "$SQL_INSTANCE" --password "$PW"
  else
    gcloud sql users create "$DB_USER" --instance "$SQL_INSTANCE" --password "$PW"
  fi
  unset PW
fi

say "SMTP password secret"
if ! gcloud secrets describe certeditor-mail-password >/dev/null 2>&1; then
  read -r -s -p "SMTP password for $MAIL_USERNAME@$MAIL_HOST (input hidden): " MAILPW; echo
  printf '%s' "$MAILPW" | gcloud secrets create certeditor-mail-password --replication-policy automatic --data-file=-
  unset MAILPW
fi
say "Mail webhook secret (for provider delivery/bounce reports)"
if ! gcloud secrets describe certeditor-mail-webhook-secret >/dev/null 2>&1; then
  openssl rand -hex 24 | tr -d '\n' | gcloud secrets create certeditor-mail-webhook-secret --replication-policy automatic --data-file=-
fi
for s in certeditor-db-password certeditor-mail-password certeditor-mail-webhook-secret; do
  gcloud secrets add-iam-policy-binding "$s" --member "serviceAccount:$SA" --role roles/secretmanager.secretAccessor >/dev/null
done

say "Done. Next: ./deploy/gcp/deploy.sh"
