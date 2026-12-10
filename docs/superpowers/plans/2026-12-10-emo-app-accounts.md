# EMO app accounts Implementation Plan (plan 2 of 4)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The Android app requires Google sign-in, takes its plan and ban state from the EMO backend, sends a Firebase ID token to the Gemini proxy, syncs what EMO knows about its owner to the server and restores it on a new phone, reports the drive's state and city, and receives notifications.

**Architecture:** Firebase Auth (Credential Manager Google sign-in) behind a domain port `AuthSession`; one OkHttp client `EmoApi` for the backend (plan 1); an `AccountRepository` that owns the signed-in/suspended/offline state and gates the whole UI and the companion service. Sync is snapshot-diff based: a new Room table `sync_state` remembers, per synced row, a stable UUID, a payload hash and `updatedAt`; the engine diffs live tables against it, pushes changes, and applies pulled records through the existing DAOs — no columns added to existing tables. The plan becomes server-authoritative (`/v1/me`), Play purchases are verified through the backend.

**Tech Stack:** Kotlin 2.0.20, Compose, Hilt 2.52, Room 2.6.1, OkHttp 4.12, kotlinx.serialization, WorkManager 2.9.1, Firebase BoM (auth + messaging only), androidx.credentials + googleid. Tests: JUnit4, coroutines-test, Turbine, OkHttp MockWebServer (new, test only).

**Spec:** `docs/superpowers/specs/2026-12-10-accounts-backend-and-admin-design.md`. Backend contract: `server/emo-backend` (plan 1, `docs/superpowers/plans/2026-12-10-emo-backend-foundation.md`). Plan 4 (getting to know the owner, feature tips, the spoken re-register line) and plan 3 (admin panel) are out of scope.

## Global Constraints

- Every Gemini call still goes only through `data/ai/GeminiClient.kt`; the build guard keeps banning Firebase AI (`com.google.firebase.ai`, `com.google.firebase.vertexai`) and the Gemini endpoints, and allows `com.google.firebase.auth` and `com.google.firebase.messaging` only.
- No `google-services.json` and no Google Services Gradle plugin: Firebase is initialised in code from `local.properties` → BuildConfig (`FIREBASE_APP_ID`, `FIREBASE_API_KEY`, `FIREBASE_PROJECT_ID` default `emopal-dc39f`, `GOOGLE_WEB_CLIENT_ID`, `EMO_API_URL`). Missing values: the app builds; the sign-in screen says "Sign-in isn't set up in this build" (debug) and stays on that screen.
- Sign-in is required: before an `Active` account the wake word, camera, mic, companion service and Gemini calls stay off.
- Offline: a signed-in driver is never locked out mid-drive — the last `/v1/me` answer holds for 72 h (`OFFLINE_GRACE_MS`, same as Play's grace). Only an explicit `ACCOUNT_SUSPENDED` (403) or a signed-out Firebase user leaves `Active`. 401 → refresh the ID token once and retry; still 401 → treat as offline (never sign out on a 401). 503 `AUTH_UNAVAILABLE`, 5xx, timeouts → offline/retry.
- ID tokens go only in `Authorization: Bearer <token>` headers (proxy rejects query tokens; Cloud Run logs URLs). Never log a token.
- Region sent to the server: `state` and `city` text only, never coordinates.
- Faces never leave the phone: cabin_member sync payload is exactly `{name, relationship, faceRegistered}`; no embedding, thumbnail or path keys in any payload (the server rejects keys matching `/embedding|thumbnail|face/i` except the cabin_member schema's `faceRegistered`).
- Synced kinds and their sources: `pet` (PetEntity), `person` (PersonEntity), `memory_fact` (MemoryFactEntity, person referenced by person UUID), `place` (PlaceEntity), `car` (CarEntity), `relationship` (CompanionStatsEntity singleton + AchievementEntity rows), `setting` (whitelisted keys below), `cabin_member` (CabinMemberEntity). Never synced: embeddings, thumbnails, journal/track history, transcripts. Profile fields (preferred name, address form, language) go through `PATCH /v1/me`, not sync. `onboarding` kind is plan 4's.
- Setting keys synced: `conversationLanguage`, `persona`, `autoLaunchEnabled`, `autoLaunchDelaySeconds`, `screenCardsEnabled`.
- Language popup choices and mapping: Hindi → ConversationLanguage.HINDI, server `hindi`; Hinglish → ConversationLanguage.HINDI, server `hinglish`; English → ConversationLanguage.ENGLISH_INDIA, server `english`. (Hinglish speakers are recognised best by the hi-IN recogniser the app already defaults to.)
- Room: replace `fallbackToDestructiveMigration()` with real migrations from v8; a schema bump must never wipe memory.
- Backend payload limits: ≤ 500 records per push, payload ≤ 8 KB, `updatedAt` ISO-8601 with offset and never in the future.
- Commits: no Co-Authored-By or Claude lines (user rule). Never print `local.properties` secrets.

## Review Focus

1. Phone offline for a whole drive with a cached Active account → EMO works normally; no sign-in screen, no lost drive.
2. Sign out with unsynced changes and no network → the user is told what isn't saved and chooses "Connect and try again" or "Sign out anyway"; a second account signing in on that phone never sees the first account's memory, faces or settings.
3. A pulled record and a local edit to the same row → the newer `updatedAt` wins on both sides; a pulled tombstone deletes the local row; a local delete pushes a tombstone.
4. Existing install with memory signs in for the first time to an account that already has server data → asked once "Restore your EMO from your account?"; Yes replaces local data with the server's, No uploads local data (server rows newer than local still win per row).
5. Proxy answers 403 ACCOUNT_SUSPENDED mid-session → the session ends politely and the suspended screen shows; 401 → one token refresh and retry; 429 MONTHLY_LIMIT → behaves like the daily cap (capped clip), never silence.

---

### Task 1: Firebase in code, narrowed build guard, `AuthSession`

**Files:**
- Modify: `gradle/libs.versions.toml`, `app/build.gradle.kts` (deps, BuildConfig fields, `checkGeminiCallSites` regex), `app/src/main/java/com/amit/emopal/EmoPalApp.kt` (init)
- Create: `domain/ports/AuthSession.kt`, `data/account/FirebaseBootstrap.kt`, `data/account/FirebaseAuthSession.kt`
- Test: `app/src/test/java/com/amit/emopal/data/account/FirebaseConfigTest.kt`

**Interfaces:**
- Produces:
  - `interface AuthSession { val uid: StateFlow<String?>; suspend fun signInWithGoogle(activity: Activity): SignInResult; suspend fun idToken(forceRefresh: Boolean = false): String?; suspend fun signOut(); val configured: Boolean }` with `sealed interface SignInResult { data class Success(val uid: String): SignInResult; data object Cancelled: SignInResult; data class Failed(val reason: String): SignInResult; data object NotConfigured: SignInResult }`.
  - `FirebaseBootstrap.options(appId, apiKey, projectId): FirebaseOptions?` — null when any value is blank; `EmoPalApp` calls `FirebaseApp.initializeApp(context, options)` only when non-null.
  - `FirebaseAuthSession` uses `CredentialManager` + `GetGoogleIdOption(serverClientId = BuildConfig.GOOGLE_WEB_CLIENT_ID, filterByAuthorizedAccounts = false)` → `GoogleAuthProvider.getCredential` → `signInWithCredential`; `idToken` = `currentUser.getIdToken(forceRefresh).await().token`; `signOut` = `FirebaseAuth.signOut()` + `CredentialManager.clearCredentialState`.
- [ ] **Step 1: Write the failing test** `FirebaseConfigTest`: `options("", "k", "p") == null`; `options("a","k","p")!!.projectId == "p"` (use the pure builder wrapper; FirebaseOptions.Builder is plain Java and works on the JVM).
- [ ] **Step 2:** Run `./gradlew :app:testDebugUnitTest --tests '*FirebaseConfigTest*'`. Expected: FAIL (missing class).
- [ ] **Step 3:** Add deps: `firebase-bom` 33.x (latest 33 line), `firebase-auth`, `firebase-messaging`, `androidx.credentials:credentials` + `credentials-play-services-auth` 1.3.x, `com.google.android.libraries.identity.googleid:googleid` 1.1.x, `kotlinx-coroutines-play-services`, test `okhttp3:mockwebserver` 4.12.0. BuildConfig fields from local.properties per Global Constraints. Guard regex: replace `com\.google\.firebase` with `com\.google\.firebase\.(ai|vertexai)`; update its comment. Implement the classes; bind `AuthSession` in a Hilt module.
- [ ] **Step 4:** Run the test (PASS), then `./gradlew :app:assembleDebug` (PASS). Then prove the guard: add `import com.google.firebase.ai.GenerativeModel` to any non-GeminiClient source, run `./gradlew :app:checkGeminiCallSites` → FAIL naming that line; remove it.
- [ ] **Step 5: Commit** `"Firebase Auth initialised in code; build guard bans only Firebase AI"`

### Task 2: `EmoApi` backend client

**Files:**
- Create: `data/account/EmoApi.kt`, `data/account/EmoApiModels.kt`
- Test: `app/src/test/java/com/amit/emopal/data/account/EmoApiTest.kt` (MockWebServer)

**Interfaces:**
- Consumes: Task 1 `AuthSession.idToken(forceRefresh)`.
- Produces: `class EmoApi(baseUrl: String, http: OkHttpClient, auth: AuthSession)` with suspend functions returning `ApiResult<T>`:
  `signIn(): ApiResult<Me>` (POST /v1/me), `updateProfile(ProfilePatch): ApiResult<Me>` (PATCH /v1/me), `putRegion(state: String, city: String): ApiResult<Unit>`, `putDevice(fcmToken: String, appVersion: String): ApiResult<Unit>`, `deleteAccount(): ApiResult<Unit>`, `verifyPurchase(token: String): ApiResult<Me>`, `syncPush(records: List<SyncRecord>): ApiResult<PushResult>`, `syncPull(since: String?): ApiResult<PullResult>`.
  `sealed interface ApiResult<out T> { data class Ok<T>(val value: T); data object Suspended; data object NotFound; data object Unauthorized; data class Unavailable(val cause: String) }`.
  Models mirror the backend exactly (camelCase JSON): `Me(user: MeUser, plan: String, planSource: String, planExpiresAt: String?, limits: JsonObject, banned: Boolean)`, `MeUser(uid, email, displayName, preferredName, addressForm, language, state, city)`, `SyncRecord(kind, id, payload: JsonObject, updatedAt: String, deleted: Boolean)`, `PushResult(accepted: List<String>, rejected: List<SyncRecord>)`, `PullResult(records: List<SyncRecord>, serverTime: String, more: Boolean, nextSince: String?)`, `ProfilePatch(preferredName: String? = null, addressForm: String? = null, language: String? = null)` (nulls omitted).
- Error mapping: 2xx → Ok; 403 with `code:"ACCOUNT_SUSPENDED"` → Suspended; 404 `ACCOUNT_NOT_FOUND` → NotFound; 401 → refresh token once (`idToken(true)`) and retry once, still 401 → Unauthorized; 409, 400 → Unavailable("<code>"); 503/5xx/IOException/timeout → Unavailable. No token available → Unauthorized without a request. Base URL blank → Unavailable("not configured"). Timeouts: connect 5 s, read 15 s.
- [ ] **Step 1: Write failing tests:** Authorization header is `Bearer t1`; 401 then 200 → one refresh (`idToken(true)` called once) and Ok; 401 twice → Unauthorized; 403 ACCOUNT_SUSPENDED → Suspended; 503 AUTH_UNAVAILABLE → Unavailable; `ProfilePatch(language="hinglish")` serialises without null fields; `syncPull(null)` sends no `since` query, `syncPull("2026-12-10T10:00:00.000123Z")` sends it URL-encoded.
- [ ] **Step 2:** Run `--tests '*EmoApiTest*'`. Expected: FAIL.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** Run. Expected: PASS.
- [ ] **Step 5: Commit** `"EmoApi: backend client with token refresh and typed errors"`

### Task 3: Account state, the sign-in gate, suspended screen

**Files:**
- Create: `domain/account/AccountState.kt` (pure), `data/account/AccountRepository.kt`, `presentation/account/SignInScreen.kt`, `presentation/account/SuspendedScreen.kt`, `presentation/account/AccountViewModel.kt`
- Modify: `MainActivity.kt` (gate before the existing `when`), `presentation/home/HomeViewModel.kt` and `service/CompanionService.kt` (don't start unless Active), `service/CarConnectWorker.kt` if it starts the service
- Test: `app/src/test/java/com/amit/emopal/domain/account/AccountStateTest.kt`, `app/src/test/java/com/amit/emopal/data/account/AccountRepositoryTest.kt`

**Interfaces:**
- Produces:
  - `sealed interface AccountState { data object NotConfigured; data object SignedOut; data object Checking; data class Active(val me: Me, val offline: Boolean); data object Suspended }`.
  - Pure `fun nextState(uid: String?, cached: CachedMe?, result: ApiResult<Me>?, now: Long): AccountState` — rules: uid null → SignedOut; Suspended → Suspended; Ok → Active(me, offline=false); Unavailable/Unauthorized with cached for the same uid and `now - cached.at < OFFLINE_GRACE_MS` → Active(cached.me, offline=true); no usable cache → Checking (retry with backoff 5 s → 60 s); NotFound → call signIn again (POST creates the user).
  - `AccountRepository { val state: StateFlow<AccountState>; suspend fun refresh(); fun reportSuspended(); suspend fun signIn(activity): SignInResult }` — caches the last `Me` JSON + time + uid in its own SharedPreferences `account`; refresh on app start, every 6 h (reuse the existing entitlement refresh loop in MainActivity), and on network regain.
  - Sign-in screen: EMO face (reuse the home face composable), one "Continue with Google" button, "Privacy" and "Terms" links (`BuildConfig.PRIVACY_URL`, `TERMS_URL` from local.properties; hidden when blank). Suspended screen: "Your account is suspended", contact line with `BuildConfig.SUPPORT_EMAIL` (blank → hidden), a "Sign out" button.
- [ ] **Step 1: Write failing tests** for `nextState`: offline 71 h with cache → Active(offline=true); 73 h → Checking; cache of a different uid → Checking; Suspended beats cache; uid null → SignedOut. `AccountRepositoryTest` with a fake EmoApi/AuthSession: suspended answer persists across a repository restart (cached flag) until a later Ok.
- [ ] **Step 2:** Run `--tests '*AccountState*' --tests '*AccountRepository*'`. Expected: FAIL.
- [ ] **Step 3:** Implement; MainActivity shows SignIn/Suspended/Checking (spinner with EMO face) before the existing screens; the permission request moves after Active. `CompanionService.start` and HomeViewModel's start path check `state.value is Active`.
- [ ] **Step 4:** Run tests (PASS) and `./gradlew :app:assembleDebug`.
- [ ] **Step 5: Commit** `"Sign-in gate: account state from the backend with a 72 h offline grace"`

### Task 4: First-run language popup and profile

**Files:**
- Create: `presentation/account/LanguagePickerDialog.kt`, `domain/account/LanguageChoice.kt`
- Modify: `AccountViewModel.kt`, `MainActivity.kt` (show once after first Active)
- Test: `app/src/test/java/com/amit/emopal/domain/account/LanguageChoiceTest.kt`

**Interfaces:**
- Produces: `enum class LanguageChoice(val serverValue: String, val conversation: ConversationLanguage) { HINDI("hindi", HINDI), HINGLISH("hinglish", HINDI), ENGLISH("english", ENGLISH_INDIA) }`; `LanguageChoice.fromServer(value: String?): LanguageChoice?`.
- Behaviour: shown when the account is Active and `me.user.language == null` and the local flag `language_asked` is false; the choice sets `ConversationLanguage` via the existing store and calls `updateProfile(ProfilePatch(language = choice.serverValue))` (queued and retried if offline). If the server already has a language (restore), apply it silently and don't show the popup. The Settings language picker also PATCHes the server value when changed (map ConversationLanguage back: HINDI → keep the current server value if it's hindi/hinglish else `hindi`; ENGLISH_* → `english`).
- [ ] **Step 1: Failing tests:** mapping table both ways; `fromServer("female") == null`.
- [ ] **Step 2:** Run. FAIL.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** Run. PASS; assembleDebug.
- [ ] **Step 5: Commit** `"First-run language popup, saved to the account"`

### Task 5: Server-authoritative plan and verified purchases

**Files:**
- Create: `data/billing/ServerEntitlements.kt`
- Modify: `data/billing/PlayBillingEntitlements.kt` (expose purchase tokens and a callback after a successful purchase/acknowledge), `di/RepositoryModule.kt` (bind `Entitlements` to `ServerEntitlements`), `data/billing/RemotePlanLimits.kt` (prefer `me.limits` when Active)
- Test: `app/src/test/java/com/amit/emopal/data/billing/ServerEntitlementsTest.kt`

**Interfaces:**
- Consumes: Task 3 `AccountRepository.state`, Task 2 `EmoApi.verifyPurchase`.
- Produces: `ServerEntitlements : Entitlements` — `plan` = debug override (debug builds) else `Plan.valueOf(me.plan)` from the Active state (offline cache included) else `Plan.FREE`; `refresh()` refreshes Play then the account; after Play reports a PURCHASED subscription token not yet verified by this uid, call `verifyPurchase(token)` and apply the returned `Me` to AccountRepository (verified tokens remembered per uid in prefs). 409 PURCHASE_OWNED_BY_ANOTHER_ACCOUNT → surface `PurchaseLaunch` message "This purchase belongs to another EMO account". `products()` and `launchPurchase()` delegate to Play. Play-only `planFor` is no longer the authority (kept for Play's own cache).
- [ ] **Step 1: Failing tests:** Active(me.plan=PRO) → plan PRO even with no Play purchases; a new PURCHASED token → verifyPurchase called once, not again on the next refresh; SignedOut → FREE; debug override wins in debug.
- [ ] **Step 2:** Run. FAIL.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** Run. PASS; existing billing tests still pass.
- [ ] **Step 5: Commit** `"Plan comes from the backend; Play purchases are verified there"`

### Task 6: Proxy calls carry the ID token

**Files:**
- Modify: `data/ai/GeminiClient.kt` (only file that talks to Gemini), the Live session code that opens the WebSocket with `LiveEndpoint.headers`, `data/ai/HybridConversationEngine.kt` / turn runner where proxy errors are handled
- Create: `domain/ports/ProxyAuth.kt` (`suspend fun bearer(forceRefresh: Boolean): String?`, `fun onSuspended()`), bound to AuthSession + AccountRepository
- Test: `app/src/test/java/com/amit/emopal/data/ai/GeminiClientProxyAuthTest.kt` (MockWebServer as the proxy)

**Interfaces:**
- Behaviour: every request to the VertexProxy backend (generateContent, telemetry, Live upgrade) adds `Authorization: Bearer <token>` next to `x-emo-key`; `/v1/plan-limits` stays key-only. 401 → `bearer(true)` and one retry; 403 `ACCOUNT_SUSPENDED` → `onSuspended()` and throw `AccountSuspendedException` (the engine ends the session with no speech; the gate shows Suspended); 429 `MONTHLY_LIMIT` → throw `MonthlyLimitException`, which the hybrid engine routes exactly like the daily cap (capped clip); 503 `AUTH_UNAVAILABLE` → the existing network-failure path (lite fallback → phone voice apology). No token (signed out) → no request, `AccountSuspendedException`-free `NotSignedInException` mapped to the network-failure path.
- [ ] **Step 1: Failing tests:** generateContent sends both headers; 401→200 retries once with a refreshed token; 403 ACCOUNT_SUSPENDED → onSuspended called and exception type; 429 MONTHLY_LIMIT → MonthlyLimitException; plan-limits request has no Authorization header; telemetry carries Bearer. Live: the endpoint headers map includes `Authorization` (unit test on the header builder).
- [ ] **Step 2:** Run. FAIL.
- [ ] **Step 3:** Implement; add the engine routing for the two exceptions with a unit test in the existing HybridConversationEngine/HybridTurnRunner test file (429 → capped route).
- [ ] **Step 4:** Run the new and existing `data/ai` tests. PASS.
- [ ] **Step 5: Commit** `"Proxy calls send the Firebase ID token; suspended and monthly-limit answers handled"`

### Task 7: Room migrations and the sync engine core

**Files:**
- Modify: `data/local/EmoDatabase.kt` (v9, add `SyncStateEntity`), `di/DatabaseModule.kt` (drop `fallbackToDestructiveMigration`, add `MIGRATION_8_9`), commit `app/schemas/...9.json`
- Create: `data/local/SyncStateEntity.kt` + `SyncStateDao`, `domain/sync/SyncEngine.kt` (pure diff), `domain/sync/StableIds.kt`
- Test: `app/src/test/java/com/amit/emopal/domain/sync/SyncEngineTest.kt`, `StableIdsTest.kt`; `app/src/androidTest/.../Migration8To9Test.kt` (MigrationTestHelper; run on the device in Task 11)

**Interfaces:**
- Produces:
  - `sync_state(kind TEXT, uuid TEXT, localKey TEXT, hash TEXT, updatedAt INTEGER, deleted INTEGER, pushed INTEGER, PRIMARY KEY(kind, uuid))`.
  - `StableIds.uuidFor(kind: String, naturalKey: String): String` — UUID v5 (SHA-1, fixed namespace UUID constant) of `"$kind:$naturalKey"`; natural keys: pet → id; person → name lowercased trimmed; memory_fact → `"${personNaturalKey}|${category}|${fact}|${createdAt}"`; place → key; car → address; relationship → `"stats"` / `"achievement:$name"`; setting → key; cabin_member → its id if already a UUID else uuidFor.
  - `data class LocalRow(kind, uuid, localKey, payload: JsonObject)`; `SyncEngine.diff(local: List<LocalRow>, state: List<SyncState>, now: Long): Diff(upserts: List<SyncRecord>, tombstones: List<SyncRecord>, newState: List<SyncState>)` — payload hash changed or new → upsert with updatedAt = now; in state but gone locally (and not already deleted) → tombstone `{}`; unchanged → nothing. `SyncEngine.applyPulled(remote: SyncRecord, state: SyncState?): Apply` → `Upsert`/`Delete`/`Ignore` by strictly newer updatedAt (ISO with offset, compare as instants).
- [ ] **Step 1: Failing tests:** uuidFor deterministic and RFC-4122 v5 shaped; diff: new row → upsert, edited row → upsert with new hash, removed row → tombstone, unchanged → empty; applyPulled: newer remote → Upsert, older → Ignore, remote tombstone newer → Delete; updatedAt formatting is ISO with `Z` and millis.
- [ ] **Step 2:** Run. FAIL.
- [ ] **Step 3:** Implement; `exportSchema` already true — make sure `ksp { arg("room.schemaLocation", ...) }` exists and commit the v9 schema JSON.
- [ ] **Step 4:** Run. PASS; assembleDebug; installing over the current v8 build must keep memory (verified on device in Task 11).
- [ ] **Step 5: Commit** `"Room v9 with real migrations; sync_state and the sync diff engine"`

### Task 8: Sync kinds, push/pull worker, first sign-in restore, sign-out and delete

**Files:**
- Create: `data/sync/SyncSources.kt` (per-kind read rows ↔ payload and apply), `data/sync/SyncRepository.kt`, `service/SyncWorker.kt`, `presentation/account/RestoreDialog.kt`, `presentation/account/SignOutDialog.kt`
- Modify: DAOs as needed (upsert/delete by natural key), `SettingsScreen.kt` + `SettingsViewModel.kt` (Account section: email, Sign out, Delete my account), `AccountRepository.kt`
- Test: `app/src/test/java/com/amit/emopal/data/sync/SyncSourcesTest.kt`, `SyncRepositoryTest.kt` (fake DAOs + fake EmoApi)

**Interfaces:**
- Consumes: Task 2 `syncPush/syncPull`, Task 7 engine, Task 3 state.
- Produces:
  - Payload shapes (camelCase): pet `{name}`; person `{name}`; memory_fact `{personId: <person uuid>|null, category, fact, createdAt}`; place `{key, name, address, savedAt}`; car `{address, name, createdAt}`; relationship stats `{...CompanionStatsEntity fields}` and achievement `{name, unlockedAt}`; setting `{key, value}` (value as JSON primitive); cabin_member `{name, relationship, faceRegistered}` where faceRegistered = the member has ≥ 1 embedding locally (or the pulled flag when it has none).
  - `SyncRepository.sync()`: pull (paging with `nextSince` until `more=false`, applying via Task 7 rules) then push in batches of ≤ 500, store rejected server copies via apply; persists `lastSince` per uid. Triggers: after Active (sign-in or app start), on `DrivingEvent.DriveEnded`, every 6 h (WorkManager periodic, network constraint), and debounced 30 s after local writes through the repositories (a simple `SyncTrigger.poke()` the repositories call).
  - First sign-in on this phone (no `lastSince` for this uid): if local synced tables have rows AND the first pull returns ≥ 1 record → `RestoreDialog` "Restore your EMO from your account?" Yes → wipe local synced rows then apply all pulled; No → keep local and push (server rows newer still win per row). Only one of the two cases → no dialog.
  - Sign-out: final `sync()`; failure → `SignOutDialog` "Some of EMO's memory isn't saved to your account yet." buttons "Connect and try again" / "Sign out anyway". Then wipe: `clearAllTables()`, delete the face thumbnail/embedding files dir, clear prefs files `account`, `turn_ledger`, sync prefs, proactive state, debug override; `AuthSession.signOut()`; state → SignedOut.
  - Delete my account: confirmation dialog stating memory and account are deleted and the Play subscription must be cancelled in Play; `deleteAccount()` → on Ok wipe as above (no final sync); on failure show the error and keep the account.
- [ ] **Step 1: Failing tests:** each kind round-trips row → payload → row; cabin_member payload has exactly the three keys; memory_fact references person by UUID and applying a pulled fact whose person is missing creates nothing until the person arrives (retry next sync); SyncRepository: pulls all pages before pushing; restore-dialog decision table (local yes/no × server yes/no); sign-out with push failure returns `NeedsConfirmation`; wipe clears every listed store (fake).
- [ ] **Step 2:** Run. FAIL.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** Run all unit tests. PASS; assembleDebug.
- [ ] **Step 5: Commit** `"Sync owner data with the account; restore, sign out and delete account"`

### Task 9: Region at drive end, FCM device and notifications, cabin re-register badge

**Files:**
- Modify: `data/vehicle/GeocoderRegionObserver.kt` (also remember the last `adminArea` + locality as `Region(state, city)`; still never exposes coordinates), `domain/ports/RegionObserver.kt` (`fun lastRegion(): Region?`)
- Create: `data/account/RegionReporter.kt` (on `DrivingEvent.DriveEnded` → `putRegion` if a region is known and it changed since the last report; retried on next drive), `service/EmoMessagingService.kt` (FirebaseMessagingService), `data/account/DeviceRegistrar.kt`
- Modify: `AndroidManifest.xml` (messaging service, default channel), `presentation/cabinmembers/*` (members restored with `faceRegistered=true` and no local embeddings show "Face not on this phone — Register face")
- Test: `RegionReporterTest.kt`, `DeviceRegistrarTest.kt`, `NotificationPolicyTest.kt`

**Interfaces:**
- `DeviceRegistrar`: on Active and on `onNewToken` → `putDevice(token, BuildConfig.VERSION_NAME)`; remembers the last registered (uid, token) pair to avoid repeats.
- Notifications: data/notification messages with optional `link` in `plans|settings|cabin_members`; tapping opens MainActivity with extra `open=<link>` which sets the matching `show*` flag. While driving (`DrivingEvent` state moving), post on a silent low-importance channel `emo_updates_quiet` (no sound, no heads-up); otherwise default channel `emo_updates`. EMO never speaks a notification.
- [ ] **Step 1: Failing tests:** region reported once per change, never with coordinates (the request body has exactly `state` and `city`); device token registered once per (uid, token); notification channel choice while moving vs parked; link → flag mapping ignores unknown links.
- [ ] **Step 2:** Run. FAIL.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** Run. PASS; assembleDebug.
- [ ] **Step 5: Commit** `"Drive-end region, FCM notifications that stay quiet while driving, re-register badge"`

### Task 10: Firebase project wiring (controller + user)

Not a subagent task; outward actions — ask before each ⏸.
- [ ] ⏸ Register the Android app `com.amit.emopal` in Firebase project `emopal-dc39f` (Firebase tools `firebase_create_app`), add the debug keystore SHA-1/SHA-256 (`firebase_create_android_sha`; read them with `./gradlew :app:signingReport`), read the SDK config (`firebase_get_sdk_config`) and write `FIREBASE_APP_ID`, `FIREBASE_API_KEY`, `GOOGLE_WEB_CLIENT_ID` into `local.properties` (never echoed).
- [ ] (user) Enable the Google provider in Firebase Authentication; create the backend's service account (plan 1 Task 9).
- [ ] Point `EMO_API_URL` at the dev backend once plan 1 Task 9 is live; until then, run the backend locally (`server/emo-backend`, `npm run dev` against the test Postgres with a dev service account) and use `adb reverse tcp:3000 tcp:3000` + `EMO_API_URL=http://localhost:3000` in a debug build (cleartext allowed for localhost in debug only).

### Task 11: On-device verification (controller)

- [ ] Install over the current v8 build: memory, places and cabin members survive (migration), then the sign-in screen appears; nothing listens before sign-in.
- [ ] Sign in → language popup once → home works; `/v1/me` shows the user in the dev DB; a Live turn and a lite turn succeed through the proxy with Bearer (proxy redeployed per plan 1 Task 9 step 6 at this point).
- [ ] Airplane mode: app restart still Active (offline grace), turns fall back as before.
- [ ] Add a place and a memory fact → appear in `emo.sync_records`; clear app data → sign in → restore offered/applied; cabin member shows "Register face".
- [ ] Drive end (debug `drive=moving` then `parked`) → `users.state/city` set.
- [ ] Ban the test user in the DB → app shows Suspended within one refresh; unban → back.
- [ ] Send a test FCM message from the console → notification arrives; quiet while `drive=moving`.
- [ ] Sign out → local data wiped; sign in with a second Google account → empty EMO.
