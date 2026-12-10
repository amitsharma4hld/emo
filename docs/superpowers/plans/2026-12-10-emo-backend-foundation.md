# EMO backend foundation Implementation Plan (plan 1 of 4)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A running EMO backend (users, plans, Play subscriptions, sync, bans, daily keep-alive and backup) on the Oracle VM next to Purely, and a Gemini proxy that only serves signed-in, unbanned users.

**Architecture:** `server/emo-backend/` is a NestJS 11 + Fastify + Drizzle service, copied in shape from Purely's backend (`~/Claude/Projects/purely/purely-backend`: read its `src/config`, `src/database`, `src/common`, `src/notifications/push.service.ts`, `test/setup-env.ts`, `Dockerfile`, `deploy/oracle/*` as the patterns to follow). Its data lives in a separate Supabase Postgres (schema `emo`). Firebase ID tokens identify users; external services (Firebase Admin, Play Developer API, Pub/Sub OIDC, BigQuery) sit behind small interfaces with fakes for tests. The Cloud Run proxy (`server/vertex-proxy/server.js`) verifies Firebase ID tokens itself and polls the backend for bans, plans and spend.

**Tech Stack:** Node 22, TypeScript 5.9 (strict), NestJS 11 + @nestjs/platform-fastify, drizzle-orm + drizzle-kit + pg, zod, firebase-admin, googleapis (androidpublisher v3), google-auth-library, @google-cloud/bigquery, Jest + ts-jest + supertest-style `app.inject`. Proxy: plain Node + `ws` + `jose` (new), tests with `node:test`.

**Spec:** `docs/superpowers/specs/2026-12-10-accounts-backend-and-admin-design.md`. Plans 2 (app), 3 (admin panel), 4 (getting to know the owner) follow and consume this plan's API.

## Global Constraints

- Separate from Purely on the shared VM: own compose project `emo` in `/opt/emo`, own `.env` and `secrets/`, own Docker network `emo_edge`; emo-api is never on Purely's `internal` network; emo-api limits `cpus: "1.0"`, `memory: 1g`. The only Purely changes: Caddy joins external network `emo_edge`, and `sites/emo.caddy` → `reverse_proxy emo-api:3000`.
- Database: Supabase Postgres, schema `emo`, reached through the session-mode pooler (port 5432); never transaction mode. Free plan for `emo-dev` and `emo-prod`.
- Secrets never in the repo, memory files, logs or images: Supabase access token (account-wide; only ever read from the `SUPABASE_ACCESS_TOKEN` shell variable at provisioning time), database URLs, Firebase/Play service-account JSON, `EMO_APP_KEY`, `INTERNAL_SECRET`.
- No precise location stored: region is `state` and `city` text only.
- Faces never reach the server: cabin members sync name, relationship, `faceRegistered` only.
- Plan names `FREE`, `PLUS`, `PRO`, `MAX`; product ids `emo_plus`, `emo_pro`, `emo_max`; base plans `monthly`, `yearly`.
- Plan limits seed (same as the app's `PlanDefaults`): FREE `{dailyTurns:10, liveTurnsPerDay:0, monthlyBudgetInr:50, webAnswersPerDay:0, cabinMembers:1, savedPlaces:2, fullMemory:false, priority:false, allTools:false}`, PLUS `{40, 2, 110, 5, 4, -1, true, false, true}`, PRO `{150, 8, 360, 30, 8, -1, true, true, true}`, MAX `{400, 400, 1400, 100, -1, -1, true, true, true}` (field order as FREE; `-1` above means unlimited and is stored and served as `2147483647`, the app's Int.MAX_VALUE: the app clamps negatives to 0).
- Language values `hindi` | `hinglish` | `english`; address form `masculine` | `feminine` | `neutral` (default `neutral`).
- Proxy fails open on its last good cache; spend ceiling = plan `monthlyBudgetInr` × 1.5.
- Commits: no `Co-Authored-By`, no Claude/session lines (user rule).
- Every Gemini call in the Android app still goes through `GeminiClient.kt` (this plan doesn't touch the app).

## Review Focus

1. A Firebase token for a user who doesn't exist yet hitting any `/v1/*` route other than `POST /v1/me` → 404 `ACCOUNT_NOT_FOUND`, never a 500 or an auto-created half user.
2. One Play purchase token sent by two different accounts → the second gets 409 `PURCHASE_OWNED_BY_ANOTHER_ACCOUNT`; the first keeps the plan.
3. A sync push with a row older than the server's copy (`updatedAt` earlier) → server keeps its copy and returns it in the response; a tombstone newer than the row wins.
4. A banned user: `POST /v1/me` → 403 `ACCOUNT_SUSPENDED`, the denylist lists them, and the proxy refuses them within one refresh (60 s) — but the proxy keeps serving everyone else when the backend is unreachable.
5. Grant expiring mid-month while a Play sub is active → effective plan is the higher of the two at each moment; after both lapse → FREE.

---

### Task 1: Backend skeleton, config, database and test harness

**Files:**
- Create: `server/emo-backend/{package.json,tsconfig.json,tsconfig.build.json,jest.config.js,drizzle.config.ts,.gitignore,.env.example,README.md}`
- Create: `server/emo-backend/src/{main.ts,app.module.ts,app.factory.ts}`, `src/config/env.ts`, `src/database/{connection.ts,database.module.ts,schema.ts,migrate.ts}`, `src/health/health.controller.ts`, `src/common/{errors.ts,problem-details.filter.ts,zod-validation.pipe.ts}`
- Create: `server/emo-backend/docker-compose.test.yml` (Postgres 16 on host port **5434**, db `emo_test`; Purely's dev DB already uses 5432)
- Test: `server/emo-backend/test/setup-env.ts`, `test/e2e/health.spec.ts`

**Interfaces:**
- Produces: `createApp(overrides?: Partial<Providers>): Promise<NestFastifyApplication>` in `src/app.factory.ts`, where `Providers` lets tests replace `FIREBASE_VERIFIER`, `PLAY_CLIENT`, `RTDN_VERIFIER`, `BIGQUERY`, `FIREBASE_ADMIN`, `CLOCK` (DI tokens exported from `src/common/tokens.ts`; `CLOCK` is `{ now(): Date }`). `ENV` token with zod-parsed `Env` (`DATABASE_URL`, `DATABASE_URL_UNPOOLED?`, `APP_ENV: 'dev'|'prod'|'test'`, `FIREBASE_PROJECT_ID`, `GOOGLE_SERVICE_ACCOUNT_B64?`, `PLAY_PACKAGE_NAME` default `com.amit.emopal`, `RTDN_AUDIENCE?`, `INTERNAL_SECRET`, `BQ_PROJECT`, `BQ_DATASET`, `BQ_TABLE`, `BACKUP_DIR` default `/backups`, `SUPER_ADMIN_EMAIL?`). `DB` token for the Drizzle client. Error shape: RFC 7807 `{type,title,status,code}` with `code` as the machine name used by every later task.

- [ ] **Step 1:** Copy Purely's `connection.ts` logic (session pooler / unpooled precedence, reject port 6543) and env/pipe/filter patterns; set every table in `schema.ts` under `pgSchema('emo')`.
- [ ] **Step 2: Write the failing test** `test/e2e/health.spec.ts`: `GET /health` → 200 `{status:'ok', db:'ok'}`; with the DB pool closed → 503 `{status:'degraded', db:'down'}`.
- [ ] **Step 3:** Run `cd server/emo-backend && docker compose -f docker-compose.test.yml up -d && npm test -- test/e2e/health.spec.ts`. Expected: FAIL (no app).
- [ ] **Step 4:** Implement `main.ts`, `app.factory.ts`, `HealthController`, `migrate.ts` (creates schema `emo` if missing, runs drizzle migrations).
- [ ] **Step 5:** Run the test again. Expected: PASS. Also `npm run lint:types` (script: `tsc --noEmit -p tsconfig.json`) clean.
- [ ] **Step 6: Commit** `"EMO backend: NestJS skeleton, Supabase-ready database, health"`

### Task 2: Users, Firebase sign-in and the `/v1/me` family

**Files:**
- Create: `src/auth/{firebase-verifier.ts,firebase-auth.guard.ts,current-user.ts}`, `src/users/{users.module.ts,users.controller.ts,users.service.ts}`, `src/bigquery/bigquery.ts`
- Modify: `src/database/schema.ts` (tables `users`, `devices`), new migration
- Test: `test/e2e/me.spec.ts`, `test/fakes/{firebase.ts,bigquery.ts}`

**Interfaces:**
- Consumes: Task 1 `createApp`, tokens, error shape.
- Produces:
  - `interface FirebaseVerifier { verify(idToken: string): Promise<{ uid: string; email: string | null; name: string | null }> }` (prod: `firebase-admin/auth` `verifyIdToken`, `checkRevoked: true`).
  - `interface FirebaseAdmin { revokeRefreshTokens(uid: string): Promise<void>; deleteUser(uid: string): Promise<void> }`.
  - `interface UsageWarehouse { anonymiseUser(uid: string): Promise<void>; monthToDate(uids?: string[]): Promise<Array<{ uid: string; month: string; turns: number; liveTurns: number; costInr: number }>> }` (prod: BigQuery DML/queries on `${BQ_PROJECT}.${BQ_DATASET}.${BQ_TABLE}` by `user_id`).
  - `FirebaseAuthGuard` (Bearer token → `req.user = { uid, email, name }`; 401 `INVALID_TOKEN`) and `@CurrentUser()`.
  - Routes: `POST /v1/me` → `MeResponse { user: { uid, email, displayName, preferredName, addressForm, language, state, city }, plan: PlanName, planSource: 'free'|'play'|'grant', planExpiresAt: string|null, limits: PlanLimits, banned: false }` (Task 3 fills plan fields; until then FREE). `PATCH /v1/me` (preferredName, addressForm, language). `PUT /v1/me/region {state, city}`. `PUT /v1/me/device {fcmToken, appVersion}`. `DELETE /v1/me`.
  - `users` columns: `id text pk` (Firebase uid), `email`, `display_name`, `preferred_name`, `address_form` (enum, default `neutral`), `language` (enum, nullable), `state`, `city`, `region_updated_at`, `banned_at`, `ban_reason`, `created_at`, `last_seen_at`. `devices`: `user_id fk cascade`, `fcm_token unique`, `app_version`, `last_seen_at`.

- [ ] **Step 1: Write failing tests** in `me.spec.ts` (fake verifier maps `"tok-<uid>"` → that uid):
  - first `POST /v1/me` creates the user and returns plan `FREE`; second call returns the same user, updates `last_seen_at`.
  - `GET`-style routes for an unknown uid (`PUT /v1/me/region`) → 404 `ACCOUNT_NOT_FOUND` (Review Focus 1).
  - missing/invalid token → 401 `INVALID_TOKEN`.
  - banned user (`banned_at` set) → `POST /v1/me` 403 `ACCOUNT_SUSPENDED`.
  - `PUT /v1/me/region {state:'Maharashtra', city:'Pune'}` stores both; a body with `lat`/`lng` → 400 (zod `.strict()`).
  - `PATCH /v1/me {addressForm:'feminine', language:'hinglish'}` stores; `addressForm:'female'` → 400.
  - `PUT /v1/me/device` twice with the same token for two users → token now belongs to the second user only.
  - `DELETE /v1/me` → 204; user and devices gone; fake warehouse `anonymiseUser` and fake admin `deleteUser` called with the uid.
- [ ] **Step 2:** Run `npm test -- test/e2e/me.spec.ts`. Expected: FAIL.
- [ ] **Step 3:** Implement guard, service, controller, migration, prod `FirebaseVerifier`/`FirebaseAdmin` (credentials from `GOOGLE_SERVICE_ACCOUNT_B64`, project `FIREBASE_PROJECT_ID`), prod `UsageWarehouse` (`UPDATE … SET user_id = NULL WHERE user_id = @uid`, parameterised).
- [ ] **Step 4:** Run the test. Expected: PASS.
- [ ] **Step 5: Commit** `"EMO backend: Firebase sign-in, users, region, devices, account deletion"`

### Task 3: Plans, grants and effective plan

**Files:**
- Create: `src/plans/{plans.module.ts,plan-limits.service.ts,effective-plan.ts,plans.controller.ts}`
- Modify: `schema.ts` (`plan_limits`, `plan_grants`, `subscriptions`), migration seeding `plan_limits` with the Global Constraints values; `users.service.ts` (`MeResponse` plan fields)
- Test: `test/unit/effective-plan.spec.ts`, `test/e2e/plans.spec.ts`

**Interfaces:**
- Produces:
  - `type PlanName = 'FREE'|'PLUS'|'PRO'|'MAX'`; `interface PlanLimits` with the nine fields in Global Constraints (camelCase).
  - `effectivePlan(input: { subs: Array<{ plan: PlanName; state: SubState; expiresAt: Date | null }>; grants: Array<{ plan: PlanName; startsAt: Date; expiresAt: Date | null; revokedAt: Date | null }>; now: Date }): { plan: PlanName; source: 'free'|'play'|'grant'; expiresAt: Date | null }`. `SubState = 'ACTIVE'|'IN_GRACE_PERIOD'|'ON_HOLD'|'PAUSED'|'CANCELED'|'EXPIRED'|'REVOKED'|'PENDING'`; ACTIVE, IN_GRACE_PERIOD and CANCELED-before-expiry grant the plan; the others don't. Ties: higher plan wins; equal plans prefer `play`.
  - `PlanLimitsService.all(): Promise<Record<PlanName, PlanLimits>>` (cached 60 s), `GET /v1/plan-limits` (public; same JSON shape the proxy serves today: `{ FREE: {...}, PLUS: {...}, ... }`).
  - `subscriptions`: `id`, `user_id`, `product_id`, `base_plan_id`, `purchase_token unique`, `state`, `expires_at`, `auto_renewing`, `linked_at`, `updated_at`. `plan_grants`: `id`, `user_id`, `plan`, `starts_at`, `expires_at`, `reason`, `granted_by`, `revoked_at`.
- [ ] **Step 1: Write failing tests** `effective-plan.spec.ts`: none → FREE/free; ACTIVE `emo_pro` → PRO/play; PLUS sub + PRO grant → PRO/grant; PRO grant expired yesterday + PLUS sub → PLUS (Review Focus 5); CANCELED with `expiresAt` tomorrow → still the plan; ON_HOLD → FREE; revoked grant ignored. `plans.spec.ts`: `GET /v1/plan-limits` equals the seed; `POST /v1/me` for a user with a PRO grant returns `plan:'PRO', planSource:'grant', limits.dailyTurns:150`.
- [ ] **Step 2:** Run. Expected: FAIL.
- [ ] **Step 3:** Implement. Product→plan map: `emo_plus`→PLUS, `emo_pro`→PRO, `emo_max`→MAX.
- [ ] **Step 4:** Run. Expected: PASS.
- [ ] **Step 5: Commit** `"EMO backend: plan limits, grants, effective plan in /v1/me"`

### Task 4: Google Play verification and real-time notifications

**Files:**
- Create: `src/play/{play.module.ts,play-client.ts,rtdn-verifier.ts,subscriptions.controller.ts,rtdn.controller.ts,subscriptions.service.ts}`
- Test: `test/e2e/play.spec.ts`, `test/fakes/play.ts`

**Interfaces:**
- Consumes: Task 3 tables and `effectivePlan`.
- Produces:
  - `interface PlayClient { getSubscription(token: string): Promise<{ productId: string; basePlanId: string; state: SubState; expiresAt: Date | null; autoRenewing: boolean; acknowledged: boolean; linkedPurchaseToken: string | null }>; acknowledge(productId: string, token: string): Promise<void> }` (prod: `androidpublisher.purchases.subscriptionsv2.get` + `purchases.subscriptions.acknowledge`; map `SUBSCRIPTION_STATE_*` to `SubState`).
  - `interface RtdnVerifier { verify(authorizationHeader: string | undefined): Promise<boolean> }` (prod: google-auth-library `verifyIdToken` with `audience = RTDN_AUDIENCE`).
  - `POST /v1/subscriptions/verify {purchaseToken}` (auth) → `MeResponse`. `POST /v1/play/rtdn` (Pub/Sub push body `{message:{data: base64 JSON}}`) → 204; re-fetches the subscription by token and updates the row; `testNotification` → 204 no-op.
- [ ] **Step 1: Write failing tests** `play.spec.ts`: verify ACTIVE `emo_plus` token → stored, acknowledged once, `/v1/me` plan PLUS; same token from a second user → 409 `PURCHASE_OWNED_BY_ANOTHER_ACCOUNT`, first user still PLUS (Review Focus 2); token whose `linkedPurchaseToken` is an older stored token (upgrade) → old row marked `EXPIRED`, new row stored for the same user; RTDN with bad OIDC → 401, nothing changes; RTDN `SUBSCRIPTION_REVOKED` → state REVOKED, plan FREE; RTDN for an unknown token → 204, nothing stored.
- [ ] **Step 2:** Run. Expected: FAIL.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** Run. Expected: PASS.
- [ ] **Step 5: Commit** `"EMO backend: Play subscription verify and RTDN"`

### Task 5: Sync push and pull

**Files:**
- Create: `src/sync/{sync.module.ts,sync.controller.ts,sync.service.ts,kinds.ts}`
- Modify: `schema.ts` (`sync_records`), migration
- Test: `test/e2e/sync.spec.ts`

**Interfaces:**
- Produces:
  - Kinds (`kinds.ts`): `profile`, `pet`, `relationship`, `memory_fact`, `person`, `place`, `car`, `setting`, `cabin_member`, `onboarding`. `cabin_member` payload schema is `.strict()` `{ name: string; relationship: string | null; faceRegistered: boolean }` (no embeddings, thumbnails or paths). Other kinds: JSON object ≤ 8 KB.
  - `sync_records`: `user_id`, `kind`, `id uuid`, `payload jsonb`, `updated_at timestamptz`, `deleted boolean`, `server_updated_at timestamptz`; pk `(user_id, kind, id)`; index `(user_id, server_updated_at)`.
  - `POST /v1/sync/push {records: SyncRecord[]}` (≤ 500) → `{ accepted: string[]; rejected: SyncRecord[] }` where `rejected` holds the server's newer copy. `GET /v1/sync/pull?since=<ISO>` → `{ records: SyncRecord[]; serverTime: string }` (records with `server_updated_at > since`, ascending, ≤ 1000, plus `more: boolean`). `SyncRecord = { kind; id; payload; updatedAt; deleted }`.
- [ ] **Step 1: Write failing tests:** push then pull returns it; push with older `updatedAt` than stored → rejected with server copy (Review Focus 3); tombstone newer than row → row deleted on pull; `cabin_member` payload with `embedding` → 400; another user's pull never sees the record; `since` paging with `more:true` at 1000.
- [ ] **Step 2:** Run. Expected: FAIL.
- [ ] **Step 3:** Implement (one transaction per push; compare `updatedAt`, equal timestamps → server wins).
- [ ] **Step 4:** Run. Expected: PASS.
- [ ] **Step 5: Commit** `"EMO backend: sync push/pull, last write wins"`

### Task 6: Internal denylist, usage rollup, keep-alive and backups

**Files:**
- Create: `src/internal/{internal.module.ts,internal.controller.ts,internal-secret.guard.ts}`, `src/jobs/{jobs.module.ts,daily.job.ts,usage-rollup.job.ts,backup.ts,run-daily.ts}`
- Modify: `schema.ts` (`usage_rollups`, `job_runs`), migration; `Dockerfile` installs `postgresql-client-16`
- Test: `test/e2e/internal.spec.ts`, `test/unit/daily-job.spec.ts`

**Interfaces:**
- Consumes: Task 2 `UsageWarehouse`, Task 3 `effectivePlan`, `PlanLimitsService`.
- Produces:
  - `GET /internal/denylist` (header `Authorization: Bearer <INTERNAL_SECRET>` — Caddy redacts it in logs — constant-time compare; else 401; secret ≥ 32 chars) → `{ generatedAt: string; banned: string[]; plans: Record<uid, PlanName>; spendInr: Record<uid, number>; limits: Record<PlanName, PlanLimits> }`. `plans` lists only non-FREE users.
  - `usage_rollups`: `user_id`, `month` (`YYYY-MM`), `turns`, `live_turns`, `cost_inr`, `updated_at`; pk `(user_id, month)`. `UsageRollupJob.run()`: hourly (Claude's call: the spec says nightly; hourly costs little and keeps the list fresher), upserts `UsageWarehouse.monthToDate()`.
  - `DailyJob.run()`: `SELECT 1` plus `SELECT count(*) FROM emo.users` (keep-alive), then `backup(dir, url)` → `pg_dump --schema=emo --format=custom` to `${BACKUP_DIR}/emo-<APP_ENV>-<YYYY-MM-DD>.dump`, deletes dumps older than 14 days; records `job_runs (name, started_at, finished_at, ok, detail)`. Scheduled with `@nestjs/schedule` cron `0 3 * * *` Asia/Kolkata; also runnable as `node dist/jobs/run-daily.js`.
- [ ] **Step 1: Write failing tests:** denylist without secret → 401; banned user listed; PRO grant user in `plans`; spend from `usage_rollups` current month; `daily-job.spec.ts` with a fake dumper: writes today's file name, removes a 15-day-old file, keeps a 13-day-old one, records `ok:false` and rethrows nothing when the dump fails.
- [ ] **Step 2:** Run. Expected: FAIL.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** Run. Expected: PASS.
- [ ] **Step 5: Commit** `"EMO backend: proxy denylist, hourly usage rollup, daily keep-alive and backup"`

### Task 7: Proxy requires sign-in, honours bans and the spend ceiling

**Files:**
- Modify: `server/vertex-proxy/server.js`, `server/vertex-proxy/package.json` (add `jose`, `"test": "node --test"`), `server/vertex-proxy/deploy.sh`
- Create: `server/vertex-proxy/auth.js`, `server/vertex-proxy/test/auth.test.js`

**Interfaces:**
- Consumes: Task 6 `/internal/denylist` shape, Task 3 `/v1/plan-limits` shape.
- Produces (`auth.js`):
  - `createTokenVerifier({ projectId, jwksUrl? })` → `verify(token): Promise<{ uid }>` using `jose.createRemoteJWKSet('https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com')`, issuer `https://securetoken.google.com/<projectId>`, audience `<projectId>`.
  - `createDenylist({ url, secret, fetch, now, refreshMs = 60000 })` → `{ start(), decide(uid): { allow: boolean; reason?: 'banned'|'spend' }, planOf(uid): PlanName, limits(): object|null }`. Fails open: before the first successful fetch, and on fetch errors, keeps the last good data (`allow:true` when none).
  - Requests: every `/v1/*` route except `/health` needs `x-emo-key` (unchanged) **and** `Authorization: Bearer <Firebase ID token>`; WebSocket `/v1/live` reads the token from the `authorization` header only (a query-string token would land in Cloud Run request logs). Banned → 403 `{error:'ACCOUNT_SUSPENDED'}`; spend ≥ 1.5 × plan `monthlyBudgetInr` → 429 `{error:'MONTHLY_LIMIT'}` (model routes only; telemetry and plan-limits still allowed).
  - Telemetry: `user_id` added to `TELEMETRY_FIELDS` and always set from the verified token, overwriting any body value. `GET /v1/plan-limits` returns `limits()` from the denylist when present, else the old `PLAN_LIMITS_JSON`.
  - Env: `FIREBASE_PROJECT_ID` (= `emopal-dc39f`), `BACKEND_URL`, `INTERNAL_SECRET`. `deploy.sh` passes them only if set and prints `ALTER TABLE … ADD COLUMN IF NOT EXISTS user_id STRING`.
- [ ] **Step 1: Write failing tests** `auth.test.js` (local JWKS via `jose.generateKeyPair`): valid token → uid; wrong audience/expired → throws; denylist with fetch rejecting from the start → `decide` allows (Review Focus 4); after one good fetch then failures → still bans the banned uid; spend 76 with FREE budget 50 → `{allow:false, reason:'spend'}`, 74 → allowed.
- [ ] **Step 2:** Run `cd server/vertex-proxy && npm i && npm test`. Expected: FAIL.
- [ ] **Step 3:** Implement `auth.js` and wire it into `server.js` routes and the upgrade handler.
- [ ] **Step 4:** Run. Expected: PASS. Then `node server.js` with no `FIREBASE_PROJECT_ID` exits with a clear message (no silent unauthenticated mode).
- [ ] **Step 5: Commit** `"Proxy: Firebase sign-in, bans and monthly spend ceiling from the EMO backend"`

### Task 8: Container, compose, deploy and CI

**Files:**
- Create: `server/emo-backend/Dockerfile` (Purely's shape, no face models; `postgresql-client-16`; non-root; healthcheck), `server/emo-backend/deploy/oracle/{compose.yml,deploy.sh,setup-network.sh,emo.caddy,server.env.example,README.md}`, `server/emo-backend/deploy/env/{dev.env,prod.env}` (non-secret settings only), `.github/workflows/emo-backend.yml`
- Test: `server/emo-backend/deploy/oracle/smoke.sh`

**Interfaces:**
- Produces: compose project `name: emo` with services `emo-api-dev` (and `emo-api-prod` under profile `prod`), network `emo_edge` (`external: true`, name `emo_edge`), volume bind `/opt/emo/backups:/backups`, `env_file: ./secrets/<env>.env`, limits per Global Constraints. `emo.caddy`: `{$EMO_DEV_HOST} { import api_defaults; reverse_proxy emo-api-dev:3000 }` (prod block commented until a domain exists). `deploy.sh <dev|prod> <tag>`: pull, run migrations in a one-off container, `up -d` only `emo-api-<env>`, wait for `/health`, roll back to the previous tag on failure. Never runs any `docker compose` command in `/opt/purely`. `setup-network.sh`: `docker network create emo_edge` if missing, then prints the exact two edits for Purely (`caddy.networks: [internal, emo_edge]` + `networks.emo_edge.external: true`, copy `emo.caddy` into `/opt/purely/sites/`) and the one command to recreate only Caddy, to be run in a quiet window. Workflow: on push touching `server/emo-backend/**` → test (Postgres service container), build `linux/arm64,linux/amd64` image `ghcr.io/amitsharma4hld/emo-backend:<sha>`, deploy to dev over SSH when `SSH_HOST` secret exists.
- [ ] **Step 1:** Write `smoke.sh`: builds the image locally, starts it against `docker-compose.test.yml` Postgres, runs migrations, curls `/health` and `/v1/plan-limits`; exits non-zero on any failure.
- [ ] **Step 2:** Run `bash server/emo-backend/deploy/oracle/smoke.sh`. Expected: FAIL (no Dockerfile).
- [ ] **Step 3:** Implement the files above. README covers: first-time setup, secrets list (names only), the Purely Caddy change and its 5–10 s blip, daily job, restore from a dump.
- [ ] **Step 4:** Run `smoke.sh`. Expected: `OK`. `docker compose -f deploy/oracle/compose.yml config` validates.
- [ ] **Step 5: Commit** `"EMO backend: container, Oracle compose next to Purely, deploy script, CI"`

### Task 9: Provision dev and go live (controller + user)

Not a subagent task: it touches external accounts. Stop and ask the user before each irreversible or outward step marked ⏸.

- [ ] **Step 1 (user):** In a terminal, `export SUPABASE_ACCESS_TOKEN=…` (never pasted to Claude again, never written to a file). ⏸ Claude creates projects `emo-dev` and `emo-prod` in ap-south-1 via the Supabase Management API, reads each project's session-pooler URL, writes it only to `server/emo-backend/.env.dev` (git-ignored) and gives the user the prod URL to store in their password manager. User then rotates the token.
- [ ] **Step 2:** Run migrations against `emo-dev`; `GET /health` from a local run against it → `db:'ok'`.
- [ ] **Step 3 (user):** Enable Firebase Authentication (Google provider) on `emopal-dc39f`; create a service account for the backend with Firebase Admin + BigQuery Data Editor/Job User + Play access; enable the Android Publisher API; link the Cloud project in Play Console. ⏸ Claude can drive the Firebase steps through the Firebase tools if the user prefers.
- [ ] **Step 4 (user):** Provide SSH for the VM (a deploy key in `~/.ssh/authorized_keys`, or run the commands themselves). ⏸ On the VM: `/opt/emo`, `setup-network.sh`, secrets, first `deploy.sh dev <sha>`.
- [ ] **Step 5:** ⏸ Late at night: apply the two Purely Caddy edits, recreate only Purely's Caddy, confirm Purely's API health and `https://emo-api-dev.130-210-50-176.sslip.io/health`.
- [ ] **Step 6:** ⏸ Redeploy the proxy with `FIREBASE_PROJECT_ID`, `BACKEND_URL`, `INTERNAL_SECRET`; run the printed `ALTER TABLE`. Until the app (plan 2) sends tokens, the current app is refused by the proxy — so this step waits for plan 2's build to be on the test phones.
- [ ] **Step 7:** Record what was done in the ledger; report the dev URLs and any user follow-ups.
