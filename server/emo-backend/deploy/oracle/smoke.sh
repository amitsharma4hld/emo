#!/usr/bin/env bash
# Builds the image for the local platform and checks it end to end against the throwaway test
# Postgres (docker-compose.test.yml, host port 5434). Needs no real secrets. Prints OK on success.
set -euo pipefail
cd "$(dirname "$0")/../.."

IMAGE="emo-backend:smoke"
NAME="emo-smoke-$$"
PORT="${SMOKE_PORT:-3917}"
DB_URL="postgres://emo:emo_test@host.docker.internal:5434/emo_test"

cleanup() { docker rm -f "$NAME" >/dev/null 2>&1 || true; }
trap cleanup EXIT

echo "==> Building image"
docker build -t "$IMAGE" .

echo "==> Starting test Postgres"
docker compose -f docker-compose.test.yml up -d --wait 2>/dev/null || docker compose -f docker-compose.test.yml up -d
for _ in $(seq 1 30); do
  docker compose -f docker-compose.test.yml exec -T db pg_isready -U emo -d emo_test >/dev/null 2>&1 && break
  sleep 1
done

echo "==> pg_dump version"
docker run --rm --entrypoint pg_dump "$IMAGE" --version | grep -E 'pg_dump \(PostgreSQL\) 17\.' >/dev/null \
  || { echo "pg_dump in the image is not 17.x"; exit 1; }

# Throwaway values only. The migration drops nothing, but a previous test run's schema is reset first.
ENV_ARGS=(
  --add-host=host.docker.internal:host-gateway
  -e APP_ENV=dev
  -e "DATABASE_URL=$DB_URL"
  -e INTERNAL_SECRET=smoke-internal-secret-0123456789abcdef
  -e FIREBASE_PROJECT_ID=emo-smoke
)
docker compose -f docker-compose.test.yml exec -T db psql -U emo -d emo_test -q \
  -c 'DROP SCHEMA IF EXISTS emo CASCADE; DROP SCHEMA IF EXISTS drizzle CASCADE;'

echo "==> Running migrations from the image"
docker run --rm "${ENV_ARGS[@]}" "$IMAGE" node dist/database/migrate.js

echo "==> Starting the container"
docker run -d --name "$NAME" -p "127.0.0.1:${PORT}:3000" "${ENV_ARGS[@]}" "$IMAGE" >/dev/null

for _ in $(seq 1 30); do
  curl -fsS "http://127.0.0.1:${PORT}/health" >/dev/null 2>&1 && break
  sleep 1
done
curl -fsS "http://127.0.0.1:${PORT}/health" >/dev/null || { docker logs "$NAME" | tail -30; echo "health failed"; exit 1; }
curl -fsS "http://127.0.0.1:${PORT}/v1/plan-limits" | grep -q '"FREE"' || { echo "plan-limits missing FREE"; exit 1; }
docker exec "$NAME" id -u | grep -qv '^0$' || { echo "container runs as root"; exit 1; }

echo OK
