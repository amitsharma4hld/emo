# EMO backend on the Oracle VM (next to Purely)

EMO runs as its own compose project `emo` in `/opt/emo`, with its own `.env`, `secrets/` and Docker
network `emo_edge`. It publishes no ports: Purely's Caddy reaches it over `emo_edge`. Purely's own
containers, network and database are never touched by `deploy.sh`.

## First-time setup

1. `sudo mkdir -p /opt/emo/secrets && sudo chown -R $USER /opt/emo`
2. Copy this directory to `/opt/emo`, and `deploy/env/` to `/opt/emo/env/` (CI does both with rsync on
   every deploy).
3. Create `/opt/emo/secrets/dev.env` (and `prod.env` later) from `server.env.example`, `chmod 600`.
   Secret names: `DATABASE_URL`, `DATABASE_URL_UNPOOLED`, `DATABASE_CA_CERT_B64`, `GOOGLE_SERVICE_ACCOUNT_B64`,
   `INTERNAL_SECRET`, `RTDN_AUDIENCE`, `RTDN_SERVICE_ACCOUNT_EMAIL`, `SUPER_ADMIN_EMAIL`.
   `DATABASE_URL` must be the Supabase **session pooler on port 5432**; 6543 is refused at startup.
   Also set `DATABASE_CA_CERT_B64`: Supabase dashboard > Project Settings > Database > SSL Configuration >
   *Download certificate* (`prod-ca-2021.crt`), then `base64 < prod-ca-2021.crt | tr -d '\n'`. The API and
   the migration runner refuse any non-local database without verified TLS (a configured CA, or
   `sslmode=verify-full` / `verify-ca` in the URL), so a dashboard URL without `sslmode` can't silently
   connect in plain text. The daily `pg_dump` uses the same CA.
4. `./setup-network.sh [hostname]` creates `emo_edge` and renders `emo.caddy`
   (default host `emo-api-dev.130-210-50-176.sslip.io`). It prints the Purely edits below.
5. Log in to ghcr.io on the VM if the image is private, then `./deploy.sh dev <git-sha>`.

`deploy.sh` creates `/opt/emo/backups/<env>` owned by uid 1000 (the container's `node` user).

## The Purely Caddy change (one time, 5-10 s Purely blip)

Run late at night. `setup-network.sh` prints these; it applies none of them.

1. In `/opt/purely/compose.yml`: `caddy.networks: [internal, emo_edge]` and top-level
   `networks: { emo_edge: { external: true, name: emo_edge } }`.
2. `cp /opt/emo/emo.caddy /opt/purely/sites/emo.caddy`
3. Validate before touching the running Caddy (on failure remove `sites/emo.caddy` and stop):
   `docker compose -f /opt/purely/compose.yml run --rm --no-deps caddy caddy validate --config /etc/caddy/Caddyfile`
4. `docker compose -f /opt/purely/compose.yml up -d --no-deps caddy`

`emo.caddy` does not import Purely's `api_defaults` (1 MB body cap); it allows 6 MB for
`POST /v1/sync/push`. The prod block stays commented until a domain exists. Its access log drops any
`X-Internal-Secret` header; the proxy sends the internal secret as `Authorization: Bearer`, which Caddy
redacts by default.

## Deploying

**Before the first prod deploy, give prod its own Firebase project and its own BigQuery table** in
`deploy/env/prod.env` (`FIREBASE_PROJECT_ID`, `BQ_PROJECT`/`BQ_DATASET`/`BQ_TABLE`). Today both environments
point at the same ones, so a dev account deletion or ban, or dev's usage rollup, would act on real customers.
`deploy.sh prod` refuses to run (before any docker command) while `prod.env` and `dev.env` share the Firebase
project or the BigQuery table. CI copies `deploy/env/` to `/opt/emo/env/` for this check; when deploying by
hand, copy it there too.

`./deploy.sh <dev|prod> <tag>`: records the tag in `/opt/emo/.env`, pulls, runs
`node dist/database/migrate.js` in a one-off container, starts only `emo-api-<env>`, waits up to
60 s for `/health`, and rolls back to the previous tag if it never turns healthy (migrations are
not rolled back). Prod uses the `prod` compose profile.

## Daily job

The Nest scheduler already runs the daily job (rollup, anonymise, backup) at 03:00 IST inside the
API container; there is no cron. To run it by hand:

    docker compose -f /opt/emo/compose.yml exec emo-api-dev node dist/jobs/run-daily.js

## Restoring from a dump

Dumps are `pg_dump --schema=emo --format=custom` files in `/opt/emo/backups/<env>/`.

    docker compose -f /opt/emo/compose.yml exec emo-api-dev \
      sh -c 'pg_restore --clean --if-exists --no-owner --dbname "$DATABASE_URL_UNPOOLED" /backups/<file>'

(Use `$DATABASE_URL` if `DATABASE_URL_UNPOOLED` is unset.) `pg_dump` in the image is 17.x to match
Supabase.

## Smoke test (laptop)

`bash deploy/oracle/smoke.sh` from `server/emo-backend`: builds the image, migrates the test
Postgres (port 5434), starts the container with throwaway env, checks `/health`, `/v1/plan-limits`
and `pg_dump` 17.x, and removes only its own container.
