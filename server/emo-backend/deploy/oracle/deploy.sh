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

# Prod must not share dev's Firebase project or BigQuery table: deleting or banning a dev test user, or dev's
# usage rollup, would act on real customers. The non-secret settings live in deploy/env/ (CI ships them to
# /opt/emo/env/). Checked before any docker command.
if [ "$ENVNAME" = "prod" ]; then
  ENV_DIR=""
  for d in env ../env; do [ -f "$d/prod.env" ] && [ -f "$d/dev.env" ] && { ENV_DIR="$d"; break; }; done
  [ -n "$ENV_DIR" ] || { echo "!! refusing prod: deploy/env/dev.env and prod.env not found next to deploy.sh (env/ or ../env/)"; exit 1; }
  envval() { sed -n "s/^$2=//p" "$ENV_DIR/$1.env" | tail -n 1 | tr -d '"'"'"' \r'; }
  if [ "$(envval prod FIREBASE_PROJECT_ID)" = "$(envval dev FIREBASE_PROJECT_ID)" ]; then
    echo "!! refusing prod: prod and dev share FIREBASE_PROJECT_ID ($(envval prod FIREBASE_PROJECT_ID)). Give prod its own Firebase project first (see README)."
    exit 1
  fi
  BQ_PROD="$(envval prod BQ_PROJECT).$(envval prod BQ_DATASET).$(envval prod BQ_TABLE)"
  BQ_DEV="$(envval dev BQ_PROJECT).$(envval dev BQ_DATASET).$(envval dev BQ_TABLE)"
  if [ "$BQ_PROD" = "$BQ_DEV" ]; then
    echo "!! refusing prod: prod and dev share the BigQuery table ${BQ_PROD}. Give prod its own table first (see README)."
    exit 1
  fi
fi

SERVICE="emo-api-${ENVNAME}"
VAR="EMO_$(echo "$ENVNAME" | tr a-z A-Z)_TAG"
PROFILE_ARGS=()
[ "$ENVNAME" = "prod" ] && PROFILE_ARGS=(--profile prod)
[ -f "secrets/${ENVNAME}.env" ] || { echo "secrets/${ENVNAME}.env missing: copy server.env.example and fill it in"; exit 1; }

# The container runs as the non-root node user (uid 1000) and writes dumps here.
BACKUP_DIR="${EMO_BACKUP_ROOT:-/opt/emo/backups}/${ENVNAME}"
mkdir -p "$BACKUP_DIR"
OWNER="$(stat -c %u "$BACKUP_DIR" 2>/dev/null || stat -f %u "$BACKUP_DIR")"
if [ "$OWNER" != "1000" ]; then
  chown 1000:1000 "$BACKUP_DIR" 2>/dev/null || sudo -n chown 1000:1000 "$BACKUP_DIR" \
    || echo "!! could not chown $BACKUP_DIR to 1000:1000; run it by hand"
fi

touch .env
PREV_TAG="$(grep -E "^${VAR}=" .env | cut -d= -f2- || true)"
set_tag() {
  if grep -qE "^${VAR}=" .env; then sed -i.bak "s|^${VAR}=.*|${VAR}=$1|" .env && rm -f .env.bak; else echo "${VAR}=$1" >> .env; fi
}

compose() { docker compose ${PROFILE_ARGS[@]+"${PROFILE_ARGS[@]}"} "$@"; }

# .env is only changed once the pull and the migrations have succeeded; until then the new tag
# reaches compose through the process environment (which overrides .env). Any failure after the
# tag is persisted restores the previous one.
DONE=0
TAG_PERSISTED=0
restore_prev() {
  if [ "$TAG_PERSISTED" = 1 ] && [ -n "$PREV_TAG" ]; then
    echo "==> Restoring ${VAR}=${PREV_TAG}"
    set_tag "$PREV_TAG"
    export "${VAR}=${PREV_TAG}"
    compose up -d --no-deps "$SERVICE" || true
  fi
}
on_exit() { [ "$DONE" = 1 ] || restore_prev; }
trap on_exit EXIT

echo "==> ${ENVNAME}: deploying ${TAG} (previous: ${PREV_TAG:-none})"
export "${VAR}=${TAG}"
# SKIP_PULL=1: the image was loaded by hand (docker save | ssh docker load), not pushed to the registry.
if [ "${SKIP_PULL:-0}" = 1 ]; then
  docker image inspect "$(compose config --images "$SERVICE")" >/dev/null || { echo "!! image for $SERVICE not loaded"; exit 1; }
else
  compose pull "$SERVICE"
fi

echo "==> Running database migrations"
compose run --rm --no-deps "$SERVICE" node dist/database/migrate.js

set_tag "$TAG"
TAG_PERSISTED=1

echo "==> Starting ${SERVICE}"
compose up -d --no-deps "$SERVICE"

echo "==> Waiting for health check (up to 60 s)"
for _ in $(seq 1 30); do
  if compose exec -T "$SERVICE" wget -qO- http://127.0.0.1:3000/health >/dev/null 2>&1; then
    DONE=1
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
fi
exit 1
