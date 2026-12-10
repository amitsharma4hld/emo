# EMO accounts, backend and admin panel — design

Date: 2026-12-10. Branch: `emo2customer`. Follows `2026-12-09-plans-and-pricing-design.md`.

## Why

EMO is going to the Play Store on Free/Plus/Pro/Max subscriptions. Today every driver is an
anonymous install: nobody can see who uses EMO, what they cost, or stop abuse, and the plan is
decided on the phone, so a patched APK can unlock Max and spend unbounded AI (final-review ruling
R12). EMO also forgets its owner when they change phones.

This adds accounts, a backend that owns users, plans and bans, an admin panel for the team, and a
first-run experience where EMO gets to know its owner slowly and keeps that knowledge across
devices.

## Goals

1. Google sign-in (Firebase Auth via the Firebase BoM) is required before EMO can be used.
2. A backend on the Oracle VM that already hosts Purely, fully separated from Purely, with its data
   in a separate Supabase account.
3. Google Play subscriptions verified server-side; the server decides each user's plan (Play
   purchase, or a plan granted from the admin panel), and bans.
4. Admin panel: see users, their plan, usage and cost; ban/unban; grant/remove plans; send
   notifications; filter the user list by region. Four roles (below).
5. First-run and getting-to-know: language popup, then EMO learns the owner slowly (what to call
   them, address form, then preferences) and introduces features for their plan slowly.
6. Everything EMO knows about its owner is saved on the phone and synced to the server, and
   restored when they sign in on a new phone.

## Non-goals

- Phone/OTP sign-in (Google only: free, one tap).
- Face data on the server. Faces stay on the phone (see Sync).
- Moving the Gemini proxy off Cloud Run.
- iOS, web app for drivers, fleet accounts.
- Shift report and early access (still "coming soon").

## Anti-goals (a failure even if it works)

- Anything that can disturb Purely: shared database, shared Redis, shared secrets, a deploy that
  restarts Purely's containers, or EMO load starving Purely's APIs.
- A driver losing EMO mid-drive because the backend or Play is briefly unreachable.
- EMO feeling like an interrogation or an ad: questions or upsells stacked in one drive.
- Precise location stored on the server.
- Secrets (Supabase token/keys, service-account JSON, proxy key) in the repo, in memory files, or
  printed in logs.

## Decisions taken with the user

- Approach **A**: a Node backend on the Oracle VM + Supabase as its database; admin panel served
  from the same backend; Gemini proxy stays on Cloud Run and gains auth checks.
  - Rejected B (app talks to Supabase directly with RLS, Supabase Edge Functions for Play and
    push): rules for plans and bans split between RLS and functions; proxy still needs its own check.
  - Rejected C (A + move the Gemini proxy to Oracle): puts EMO's live voice next to Purely so a
    spike in one slows the other; rebuilds a proxy that works.
- Sign-in required before use. Google sign-in only.
- Region: each user's state and city from their most recent drive, never a precise location;
  the privacy policy says so. The list filters on it.
- Usage and cost: read from the BigQuery telemetry table, mapped to the user.
- Roles: super-admin (the owner), admin (manager), marketing, finance — permissions in the table
  below (proposed by Claude, accepted).
- Onboarding: language popup on first launch; EMO asks what to call them and their address form
  (for Hindi grammar: "aaye"/"aayi"), then learns the rest slowly; features introduced slowly,
  matched to plan, with upgrade mentions only when a limit is actually hit.
- Faces stay on the phone. The server keeps, per cabin member, the name, relationship and a
  "face registered" flag, so after sign-in on a new phone EMO lists whom to re-register.

## Architecture

```
Phone (EMO app)
  ├─ Firebase Auth (Google) ──────────────► ID token on every backend and proxy call
  ├─ Play Billing ── purchase token ──────► backend /v1/subscriptions/verify
  ├─ backend API (profile, sync, region, FCM token, plan)
  └─ Gemini proxy (Cloud Run) ──► Vertex; telemetry ──► BigQuery (now with user_id)

Oracle VM (shared with Purely, separate everything)
  Caddy (Purely's, ports 80/443) ──► emo-api container (own compose project "emo")
  emo-api: NestJS + Fastify + Drizzle, also serves the admin SPA
      ├─► Supabase Postgres (separate Supabase account, Mumbai region)
      ├─► Google Play Developer API + Pub/Sub RTDN push (subscription events)
      ├─► BigQuery (usage and cost per user)
      └─► Firebase Admin (verify tokens, revoke sessions, FCM push)
```

### Stack (Claude's call: mirror Purely so both projects work the same way)

- Backend: Node 22, NestJS 11 + Fastify, Drizzle ORM, zod validation, Jest. New repo folder
  `server/emo-backend/` in this repo (next to `server/vertex-proxy/`).
- Admin panel: Vite + React + TypeScript, built to static files and served by emo-api under
  `/admin`. Folder `server/emo-admin/`.
- Container image built by GitHub Actions to GHCR (arm64), deployed over SSH like Purely.

### Isolation from Purely on the same VM

- Own compose project `emo` in `/opt/emo` (own compose file, own `.env`, own `secrets/`), never
  `/opt/purely`. Its own deploy script only touches `emo` services.
- emo-api runs on its own Docker network `emo_edge`. Purely's Caddy is attached to `emo_edge`
  (one external-network line on Purely's `caddy` service) and gets one site file
  `sites/emo.caddy` → `reverse_proxy emo-api:3000`. These two lines are the only changes to Purely's
  deploy, and emo-api cannot reach Purely's Postgres or Redis (different network).
- Attaching Caddy to the new network recreates Purely's Caddy container once: a 5–10 s blip for
  Purely's API, approved by the user, done late at night. `emo_edge` is created before Purely's
  compose is changed (Purely's compose fails if the external network doesn't exist).
- Resource limits on emo-api (1 CPU, 1 GB to start) so EMO can't starve Purely.
- No Postgres or Redis on the VM for EMO: data lives in Supabase. Rate-limit and cache state is
  in-process (single instance) to start.
- Host names: `emo-api.<domain>` (until a domain exists, `emo-api.130-210-50-176.sslip.io`, the same
  scheme Purely uses).

### Supabase

- A separate Supabase account (not Purely's). Two projects: `emo-dev` and `emo-prod`, region
  Mumbai (ap-south-1), both on the free plan for now (user's decision: few users yet; move prod to
  paid when traffic grows).
- Free projects pause after about a week without activity and have no managed backups, so emo-api
  runs a daily job (user's decision) that, for each project: runs a real query so it never counts
  as idle, and dumps the `emo` schema (`pg_dump`) to `/opt/emo/backups` on the VM, keeping the last
  14 days (backup half is Claude's call). The job's last success shows in the admin panel; a
  failure is logged loudly.
- The VM reaches Supabase only through the connection pooler (IPv4); the direct host is IPv6-only.
  Use the session-mode pooler (port 5432) for the API, migrations and `pg_dump`: a long-running
  server with its own pool needs session features that transaction mode (6543) drops (amended
  2026-12-10 while planning, matching Purely's `connection.ts`). Supabase is used as Postgres only (Drizzle over the pooled connection
  string); no Supabase Auth, no RLS-facing client in the app.
- The Supabase personal access token the user gave is account-wide. It's used only by the person
  or tool creating the projects, never stored in the repo, memory files, or the server; the
  server gets only its project's database URL. Rotate the token after setup.

### Firebase

- A Firebase project for EMO only, attached to the GCP project that already hosts the Vertex
  proxy and BigQuery (Claude's call: one place for IAM and billing; the proxy can verify tokens
  without cross-project setup). Not Purely's Firebase project.
- App adds the Firebase BoM with `firebase-auth` and `firebase-messaging` only, plus Credential
  Manager for the Google sign-in sheet. `google-services.json` is committed only if it holds no
  secrets (it holds none; it's an identifier file) — dev and prod each have their own.
- The build guard `checkGeminiCallSites` currently fails on any `com.google.firebase`. It is
  narrowed to ban Gemini through Firebase (`com.google.firebase.ai`, `firebase-vertexai`) and the
  Gemini endpoints; Auth and Messaging are allowed. Every Gemini call still goes through
  `GeminiClient.kt`.

## Sign-in and the app gate

- First launch: a sign-in screen (EMO's face, one "Continue with Google" button, privacy and terms
  links). Nothing else in the app works before sign-in; the wake word, camera and mic stay off.
- After Google sign-in: `POST /v1/me` with the ID token creates or returns the user. Response:
  profile, plan, ban state, synced data (on a new phone), feature flags.
- Banned user: a full-screen "Your account is suspended" with a contact address; EMO doesn't open.
- Sign-out (Settings): local EMO data for that account is wiped from the phone after a final sync,
  so a second person signing in on the same phone never sees the first person's memory. If that
  sync can't finish (offline), sign-out says what isn't saved yet and offers "Connect and try
  again" or "Sign out anyway" (unsaved changes lost). Claude's call.
- Existing installs (anyone who used EMO before accounts): on first sign-in, the phone's existing
  data is uploaded as that account's data, unless the server already has data for the account, in
  which case the server wins and the local copy is discarded (asked once: "Restore your EMO from
  your account?"). Claude's call.
- Offline: the app keeps the last known session for up to 72 h (same grace as plans). The Firebase
  token refreshes itself; no network on a drive never locks a signed-in driver out.

## Plans, subscriptions and bans (server is the source of truth)

- Purchases still happen through Play Billing in the app (Task 10 code). After a purchase the app
  sends the purchase token to `POST /v1/subscriptions/verify`; the server checks it with
  `purchases.subscriptionsv2.get`, acknowledges it, links it to the user (a token already linked
  to another user is refused), and stores state and expiry.
- Play Real-time Developer Notifications (Pub/Sub push to `POST /v1/play/rtdn`, verified by the
  push subscription's OIDC token) keep renewals, cancellations, grace period, on-hold, refunds and
  revocations current.
- Effective plan = highest of: active Play subscription, active admin grant (has an expiry and a
  reason). Ban beats everything.
- The app reads its plan from `/v1/me` (and refreshes it with the existing session-open and 6 h
  refresh). Local Play-only `planFor` becomes the offline fallback, not the authority.
- Plan limits (`PLAN_LIMITS_JSON` today) move into a table editable by the super-admin; the proxy's
  `/v1/plan-limits` reads from the backend. Existing defaults stay as the seed.

### Gemini proxy changes (Cloud Run)

- Every request needs a Firebase ID token (`Authorization: Bearer`), verified locally against
  Google's public keys (cached). The shared app key stays as a second factor during rollout.
- The proxy keeps a cached list (refreshed every 60 s from `GET /internal/denylist` on emo-api,
  service-to-service secret) of banned user IDs and per-user plan, and refuses banned users. On
  ban the backend also revokes the user's Firebase refresh tokens.
- Telemetry rows are stamped with `user_id` from the verified token (never trusted from the app
  body). The BigQuery table gains a `user_id` column.
- Server-side per-user AI spend ceiling: the proxy refuses model calls once a user's month spend
  (from telemetry, cached) passes their plan's monthly budget × 1.5 (budgets from
  `PlanDefaults`: Free ₹50, Plus ₹110, Pro ₹360, Max ₹1,400; editable with the plan limits).
  Claude's call: the client paces normally; this only stops a patched client.
- When emo-api or BigQuery is unreachable the proxy fails open on its last good cache (denylist,
  plans, spend); at a cold start with no cache it serves the request, logs it, and keeps retrying
  the backend. Claude's call: a VM blip must never silence EMO mid-drive; a ban is at most a few
  minutes late in that window, and token revocation still applies.
- Cutover: EMO isn't on the Play Store yet, so there are no public installs without accounts. The
  first proxy deploy after the accounts release requires an ID token on every call; the shared app
  key stays as a second factor. Test phones update to the new build. Deploy order: backend, then
  proxy, then app. Claude's call.

## Usage and cost

- Source: the BigQuery telemetry table (`cost_inr`, turn counts, per session), now keyed by
  `user_id`.
- User detail page: queried live from BigQuery through emo-api (parameterised, per user, this
  month and last 30 days), cached 10 min.
- User list (sort and filter by cost and usage): a nightly job rolls up per-user month-to-date
  totals from BigQuery into a Supabase table, so the list doesn't hit BigQuery on every page.
  Claude's call.

## Region

- When a drive ends, the app sends the state and city of the drive's last known region (from
  the existing `GeocoderRegionObserver`) to `PUT /v1/me/region`. Only state and city text, with a
  timestamp. No coordinates are ever sent.

## Sync (what follows the owner to a new phone)

- Synced, per user: profile (what EMO calls them, address form, language), EMO's name,
  relationship level, memory facts, people, places, cars, drive mode and other settings,
  onboarding progress (questions asked, tips shown, upgrade nudges sent), cabin members (name,
  relationship, `faceRegistered` flag; no embeddings, no thumbnails).
- Never synced: face embeddings and thumbnails, journal/track history, raw transcripts.
- Protocol: each synced row has a stable UUID, `updatedAt` and a `deleted` tombstone. The app
  writes locally first (Room stays the source for the UI), then pushes changes in batches
  (`POST /v1/sync/push`) when online; `GET /v1/sync/pull?since=` on sign-in and session start.
  Conflicts: last write wins per row. Claude's call: one owner per account, conflicts are rare.
  Local edits are stamped when the phone syncs, not when they are made, so "newer wins" is
  sync-time order; on "keep this phone's data" the phone's overlapping non-default rows win.
- Room entities get the UUID, `updatedAt`, `deleted` and `syncState` columns (a migration).
- After sign-in on a new phone with cabin members whose `faceRegistered` is true, EMO says who
  needs re-registering in one line, and the Cabin members screen shows them with a "Register face"
  button.

## First run and getting to know the owner

1. Google sign-in.
2. Language popup (Hindi / Hinglish / English), the same choice as in Settings, shown once.
3. EMO greets in that language and asks only what to call them.

Then, slowly:

- At most one getting-to-know question per drive, asked when the drive is calm: never while
  navigating, on a call, during a sleepiness or look-away warning, or right after a tool action.
  If they brush it off, EMO drops it and may try another day (max 2 tries per question).
- Order: what to call them (first session) → address form, asked once and gently
  ("aapse baat karte waqt 'aaye' bolun ya 'aayi'?") — never guessed from the name → then over days:
  music taste, home and work, usual routes, who rides with them, what they like to talk about.
- Answers go into the existing memory (facts, places, people) and the profile; they shape greeting
  and tone the way remembered facts already do.
- Feature tips: at most one per drive, chosen for the plan and skipping features they already use
  (e.g. "bol do 'le chalo', main raasta laga dunga").
- Upgrade mentions: only when the driver hits a limit (daily cap, web answer on Free, more cabin
  members), at most one a week, one line, pointing to Plans. Never during safety moments.
- Mechanism: the existing hint path (`[...]` app notes, R7: Lite, no filler, never Live, skipped at
  the cap) carries "ask this now" / "mention this feature" hints; an on-device scheduler decides
  when and records progress, which syncs.

## Notifications

- The app registers its FCM token with `PUT /v1/me/device`.
- Admin composes a title and body (and optional deep link: Plans, Settings, Cabin members), picks
  one user or a segment (plan, region, last active, signed up between), previews the count, and
  sends. Sent through Firebase Admin multicast in batches of 500, logged with who sent it.
- In the car, a notification never speaks or pops over EMO while driving; it waits in the shade.

## Admin panel

Staff sign in with Google through the same Firebase project; only emails in the `staff` table with
an active role get in. The super-admin is seeded from a server env var (the owner's Google
account), not hard-coded.

| | Super-admin | Admin (manager) | Marketing | Finance |
|---|---|---|---|---|
| See users (list, region filter, search) | ✓ | ✓ | ✓ | ✓ |
| See email and name | ✓ | ✓ | ✓ | – |
| See usage | ✓ | ✓ | ✓ | ✓ |
| See cost (₹ per user / month) | ✓ | ✓ | – | ✓ |
| See revenue and subscriptions | ✓ | ✓ | – | ✓ |
| Ban / unban | ✓ | ✓ | – | – |
| Grant / remove plan | ✓ | ✓ | – | ✓ (refunds or goodwill, reason required) |
| Send notifications | ✓ | ✓ | ✓ | – |
| Add / remove staff, change roles | ✓ | – | – | – |
| Change plan limits | ✓ | – | – | – |
| See audit log | ✓ | – | – | – |

Every ban, unban, grant, removal, notification and staff change is written to an audit log
(who, what, when, reason). Permissions are enforced in the API, not only hidden in the UI.

Pages: Users (list + filters: plan, state, city, active in last N days, banned; search by name or
email), User detail (profile, plan history, usage and cost charts, devices, cabin members count,
actions), Notifications (compose, history), Revenue (active subs by plan, MRR, churn — finance),
Plan limits, Staff, Audit log.

## Data model (Supabase, schema `emo`)

`users` (id = Firebase uid, email, display name, created, last seen, language (`hindi` /
`hinglish` / `english`, matching the app's DriverLanguage), address form (`masculine` / `feminine`
/ `neutral`, default neutral until asked),
preferred name, state, city, region updated, banned flag + reason), `subscriptions` (user, product,
base plan, purchase token, state, expiry, auto-renew, linked at), `plan_grants` (user, plan,
starts, expires, reason, granted by), `devices` (user, FCM token, app version, last seen),
`sync_*` tables mirroring the synced Room entities (user-scoped, uuid, updated_at, deleted),
`cabin_members` (user, uuid, name, relationship, face_registered), `onboarding_progress`,
`usage_rollups` (user, month, turns, live turns, cost_inr), `plan_limits`, `staff` (email, role,
active), `notifications` (sent by, segment, counts), `audit_log`.

## Privacy and Play requirements

- In-app "Delete my account" (Settings) and a web page for deletion requests (Play policy):
  deletes the user's rows in Supabase, revokes Firebase, cancels nothing on Play (the user manages
  the subscription in Play; the page says so), and anonymises their BigQuery telemetry (sets
  `user_id` to null; costs stay for accounting). Claude's call.
- Privacy policy updated: Google account data, state/city of the last drive, usage, synced memory;
  faces never leave the phone.
- Play Data safety form updated to match.

## Testing and rollout

- Backend: unit tests (plan resolution, permissions per role, sync merge, segment queries) and
  e2e tests against a local Postgres; Play and FCM calls behind interfaces with fakes.
- App: unit tests for sync merge, onboarding scheduler, gate states; on-device check of sign-in,
  restore on a second phone (or after clear-data), ban, granted plan, notification receipt.
- Rollout: dev stack first (emo-dev Supabase, dev Firebase app, dev host), then prod. Purely's
  containers must show no restart during EMO deploys.

## User steps (can't be automated here)

- Play subscription products don't exist yet (from the plans work); backend Play code is built
  and tested against fakes, then checked end to end with a licence-tester account once they do.
- Create the Supabase account/projects (or let Claude do it with the token, then rotate it).
- Add Firebase to the GCP project; enable Google sign-in; add the app's SHA-1/SHA-256 (debug and
  release).
- Play Console: link the Google Cloud project, give the backend's service account access to
  financial data/orders, set up RTDN to the Pub/Sub topic.
- SSH access to the Oracle VM for the first setup; a GHCR read token on the VM (as Purely).
- A domain (optional; sslip.io works meanwhile).

## Left to the builder

Module layout, exact table columns and indexes, API shapes beyond the endpoints named, admin page
styling (follow Purely admin's look), cache sizes, batch sizes, job scheduling mechanism.
