#!/usr/bin/env sh
# Nightly backup for the single-server deployment: a compressed PostgreSQL dump and, when files are
# stored on the server (STORAGE_DRIVER=local), an archive of the file volume. Copy the output off
# the server (e.g. `rclone copy`, `aws s3 cp`). Run from deploy/:  ./backup.sh /var/backups/certeditor
# With STORAGE_DRIVER=s3, enable bucket versioning instead; the PDFs never change after issue.
set -eu
OUT=${1:-./backups}
STAMP=$(date -u +%Y%m%dT%H%M%SZ)
COMPOSE="docker compose -f docker-compose.prod.yml --env-file .env"
mkdir -p "$OUT"
$COMPOSE exec -T db sh -c 'pg_dump -U "$POSTGRES_USER" -d certeditor --format=custom' > "$OUT/db-$STAMP.dump"
echo "database -> $OUT/db-$STAMP.dump"
if grep -q '^STORAGE_DRIVER=local' .env; then
  $COMPOSE exec -T app tar -C /app/data -czf - files > "$OUT/files-$STAMP.tar.gz"
  echo "files    -> $OUT/files-$STAMP.tar.gz"
fi
# Keep 14 days locally.
find "$OUT" -type f -mtime +14 -delete
