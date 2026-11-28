#!/usr/bin/env sh
# Restores a database dump (and optionally a files archive) made by backup.sh. Stops the app first.
#   ./restore.sh backups/db-20261128T020000Z.dump [backups/files-20261128T020000Z.tar.gz]
set -eu
DUMP=$1
FILES=${2:-}
COMPOSE="docker compose -f docker-compose.prod.yml --env-file .env"
$COMPOSE stop app
$COMPOSE exec -T db sh -c 'pg_restore -U "$POSTGRES_USER" -d certeditor --clean --if-exists --no-owner' < "$DUMP"
if [ -n "$FILES" ]; then
  $COMPOSE run --rm -T --entrypoint sh app -c 'rm -rf /app/data/files && tar -C /app/data -xzf -' < "$FILES"
fi
$COMPOSE start app
echo "restored"
