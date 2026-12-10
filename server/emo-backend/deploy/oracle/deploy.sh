#!/usr/bin/env bash
# Deploys one EMO environment to a specific image tag, with migrations, health check and rollback.
#   ./deploy.sh dev  <git-sha>
#   ./deploy.sh prod <git-sha>
# Touches only the emo compose project in this directory.
set -euo pipefail
cd "$(dirname "$0")"

ENVNAME="${1:?usage: deploy.sh dev|prod <image-tag>}"
TAG="${2:?usage: deploy.sh dev|prod <image-tag>}"
case "$ENVNAME" in dev|prod) ;; *) echo "unknown environment $ENVNAME"; exit 1 ;; esac

SERVICE="emo-api-${ENVNAME}"
VAR="EMO_$(echo "$ENVNAME" | tr a-z A-Z)_TAG"
PROFILE_ARGS=()
[ "$ENVNAME" = "prod" ] && PROFILE_ARGS=(--profile prod)
[ -f "secrets/${ENVNAME}.env" ] || { echo "secrets/${ENVNAME}.env missing: copy server.env.example and fill it in"; exit 1; }

# The container runs as the non-root node user (uid 1000) and writes dumps here.
BACKUP_DIR="/opt/emo/backups/${ENVNAME}"
mkdir -p "$BACKUP_DIR"
if [ "$(stat -c %u "$BACKUP_DIR")" != "1000" ]; then
  chown 1000:1000 "$BACKUP_DIR" 2>/dev/null || sudo chown 1000:1000 "$BACKUP_DIR"
fi

touch .env
PREV_TAG="$(grep -E "^${VAR}=" .env | cut -d= -f2- || true)"
set_tag() {
  if grep -qE "^${VAR}=" .env; then sed -i "s|^${VAR}=.*|${VAR}=$1|" .env; else echo "${VAR}=$1" >> .env; fi
}

compose() { docker compose "${PROFILE_ARGS[@]}" "$@"; }

echo "==> ${ENVNAME}: deploying ${TAG} (previous: ${PREV_TAG:-none})"
set_tag "$TAG"
compose pull "$SERVICE"

echo "==> Running database migrations"
compose run --rm --no-deps "$SERVICE" node dist/database/migrate.js

echo "==> Starting ${SERVICE}"
compose up -d --no-deps "$SERVICE"

echo "==> Waiting for health check (up to 60 s)"
for _ in $(seq 1 30); do
  if compose exec -T "$SERVICE" wget -qO- http://127.0.0.1:3000/health >/dev/null 2>&1; then
    echo "==> ${ENVNAME} is healthy on ${TAG}"
    docker image prune -f --filter "until=168h" >/dev/null || true
    exit 0
  fi
  sleep 2
done

echo "!! ${SERVICE} did not become healthy; recent logs:"
compose logs --tail 50 "$SERVICE" || true
if [ -n "$PREV_TAG" ]; then
  echo "==> Rolling back to ${PREV_TAG} (database migrations are not rolled back)"
  set_tag "$PREV_TAG"
  compose up -d --no-deps "$SERVICE"
fi
exit 1
