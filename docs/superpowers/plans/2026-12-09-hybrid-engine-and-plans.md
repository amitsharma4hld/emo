# Hybrid voice engine and subscription plans: implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** EMO answers every turn through a hidden mix of 3.5-flash-lite and Gemini Live in one voice. Each turn is gated by the user's Play subscription plan and paced by a monthly AI budget per user.

**Architecture:** The phone's speech recognizer (as the text engine does today) turns speech into text. A pure `TurnPlanner` routes each utterance:
- on-device shortcut (safety and basic commands, free)
- daily cap reached
- flash-lite (commands), with an instant filler clip, then the reply read aloud by a minimal Live "reader" session
- a Live "persona" session that takes the text and answers in audio (conversation, while the budget allows)

Both models share one history. A turn ledger records the cost of every turn. Play Billing sets the plan. Plan limits can be tuned remotely through the proxy.

**Tech Stack:** Kotlin, Coroutines/Flow, Hilt, Jetpack Compose, OkHttp WebSocket (existing `GeminiLiveConnection`), Google Play Billing Library (billing-ktx), Node proxy (`server/vertex-proxy`).

**Spec:** `docs/superpowers/specs/2026-12-09-plans-and-pricing-design.md`

## Global Constraints

- Branch `emo2customer` only; `hack2skill` stays untouched.
- No Claude attribution in commit messages: no `Co-Authored-By: Claude` line and no session line.
- Every Gemini call goes through `data/ai/GeminiClient.kt` and its `openLive` (the build guard enforces this).
- Users never see Live vs flash-lite. No UI, copy, or store text mentions models or engines.
- One voice: Live voice `"Puck"` (`BuildConfig.GEMINI_LIVE_VOICE` default) for persona, reader and fillers.
- Flash-lite model id `gemini-3.5-flash-lite`, thinking off (`thinkingBudget: 0`, accepted in the 2026-12-09 replay).
- Prices (USD per 1M tokens): flash-lite in 0.30, cached in 0.03, out 2.50. Live: `LivePrices.GEMINI_3_8_LIVE`. ₹92 per $.
- Plan defaults are copied verbatim from the spec. The table in Task 3 is the source.
- Safety (sleepiness watch and its voice shortcuts) works on every plan, Free included, and never counts against the daily cap.
- Limits reset at local midnight. The monthly budget resets on the 1st, local time.
- Proxy redeploys are run by the user (`server/vertex-proxy/deploy.sh`); auto mode can't.
- Test command: `./gradlew :app:testDebugUnitTest --tests '<fqcn>'`.

## Review Focus

1. **Negated sleepiness.** "अब मुझे नींद नहीं आ रही है" must not start the watch. Test in Task 5.
2. **Day and month boundaries.** A turn at 23:59 and one at 00:01 count on different days. Spend from last month doesn't count against this month's budget. Test in Task 2.
3. **Subscription lapses or goes offline.** An expired or refunded subscription drops to Free on refresh. If the refresh fails offline, the last known plan is kept for 72 h, then Free. Test in Task 10.
4. **Transcription junk.** Live output transcriptions like `🧠[hi]<not en>…✨` must never reach history or the screen. Test in Task 6.
5. **Persona session drops mid-turn.** If Live closes (1006/1011) mid-turn, that turn is answered by flash-lite + reader, never silence. Test in Task 8.

Out of this plan (follow-up plan): the shift report (Pro+), early access (Max), fleet accounts, and trimming the Live persona prompt and tool list. That last cost cut is best done once Task 12 shows which tools Live turns actually use.

---

### Task 1: flash-lite as the text model, cache-friendly prompt, replay harness

**Files:**
- Modify: `app/src/main/java/com/amit/emopal/data/ai/GeminiClient.kt` (`MODEL_FALLBACKS`, `thinkingConfigFor`, `GeminiChat`)
- Modify: `app/src/main/java/com/amit/emopal/data/ai/PersonaPrompt.kt`
- Create: `scripts/replay_models.mjs` (from the scratchpad harness: `/private/tmp/claude-502/s/288757713505/scratchpad/replay/replay.mjs`, with paths taken from arguments)
- Test: `app/src/test/java/com/amit/emopal/data/ai/GeminiWireFormatTest.kt`, `app/src/test/java/com/amit/emopal/data/ai/PersonaPromptTest.kt` (new)

**Interfaces:**
- Produces:
  - `GeminiClient.LITE_CHAIN = listOf("gemini-3.5-flash-lite")`
  - `GeminiClient.PRIORITY_CHAIN = listOf("gemini-3.5-flash-lite", "gemini-3.8-flash")`
  - `GeminiClient.startChat(systemInstruction, tools, policy, caller, chain: List<String> = MODEL_FALLBACKS, preamble: List<Content> = emptyList()): GeminiChat`
  - `GeminiChat.appendHistory(user: String, model: String)`
  - `PersonaPrompt.static(): String`
  - `PersonaPrompt.session(context: SessionContext): String`

- [ ] **Step 1: Write failing tests**
  - `thinkingConfigFor("gemini-3.5-flash-lite")` returns `{"thinkingBudget":0}`. Other 3.x models still return `{"thinkingLevel":"LOW"}`.
  - `PersonaPromptTest.static_is_identical_for_any_context`: two contexts differing in `petName`, `remembered`, `knownPlaces` and `musicPlaying` give an identical `static()`. `static()` contains none of those values.
  - `PersonaPromptTest.session_carries_context`: `session(ctx)` contains `ctx.petName`, every `knownPlaces` entry and `musicPlaying`.
  - `appendHistory("hi", "hello")` adds a user turn then a model turn. The next request body's `contents` starts with them, after any `preamble`.
- [ ] **Step 2: Run them, expect FAIL**
- [ ] **Step 3: Implement**
  - Split `PersonaPrompt.build` into `static()` (all fixed rules: persona, how to talk, tools guidance) and `session(ctx)` (everything from `SessionContext`). `build(ctx)` stays as `static() + session(ctx)` for the Live persona session.
  - The flash-lite chat gets `systemInstruction = static()`, and `session(ctx)` as a single user `preamble` turn. That way the cached prefix (system instruction + tools) is identical across sessions and users.
  - Add the `"gemini-3.5-flash-lite"` branch to `thinkingConfigFor`.
- [ ] **Step 4: Run tests, expect PASS**
- [ ] **Step 5: Measure.**
  - Run `node scripts/replay_models.mjs lite out.json` against `adb pull`ed `live_turns.csv`, with the system instruction set to `static()`.
  - Expected: cache hit ≥ 90% of prompt tokens (was 75.9%), and the average cost per turn reported ≤ ₹0.07.
- [ ] **Step 6: Commit** `git commit -m "Text model: 3.5-flash-lite, thinking off, cache-friendly persona prompt"`

### Task 2: turn cost and the turn ledger

**Files:**
- Create: `app/src/main/java/com/amit/emopal/domain/metrics/TurnCost.kt`
- Create: `app/src/main/java/com/amit/emopal/domain/ports/TurnLedger.kt`
- Create: `app/src/main/java/com/amit/emopal/data/usage/PrefsTurnLedger.kt` (SharedPreferences `turn_ledger`, one JSON value per local date `yyyy-MM-dd`)
- Modify: `app/src/main/java/com/amit/emopal/di/RepositoryModule.kt` (bind)
- Test: `app/src/test/java/com/amit/emopal/domain/TurnCostTest.kt`, `app/src/test/java/com/amit/emopal/data/PrefsTurnLedgerTest.kt` (fake `Clock` from `core/Clock.kt`, in-memory prefs)

**Interfaces:**
- Produces:
  - `enum class TurnEngine { SHORTCUT, LITE, LIVE, READER }`
  - `data class TurnCost(val engine: TurnEngine, val promptTokens: Int, val cachedTokens: Int, val outputTokens: Int, val audioInTokens: Int, val audioOutTokens: Int, val inr: Double)`
  - `object TurnPricing { const val USD_INR = 92.0; fun liteInr(prompt: Int, cached: Int, output: Int): Double; fun liveInr(usage: LiveUsage): Double }`
  - `data class DayUsage(val turns: Int, val liveTurns: Int, val webAnswers: Int, val inr: Double)`
  - `interface TurnLedger { fun record(turn: TurnEngine, costs: List<TurnCost>, webAnswer: Boolean = false); fun today(): DayUsage; fun monthSpentInr(): Double }`. A turn counts once in `turns` (SHORTCUT turns are not counted). `liveTurns` counts turns whose engine is LIVE.

- [ ] **Step 1: Write failing tests**
  - `liteInr(prompt = 7361, cached = 7000, output = 22)` = ((361 × 0.30 + 7000 × 0.03 + 22 × 2.50) / 1e6) × 92, within 1e-9.
  - `liveInr` matches `LiveCostModel.costUsd(GEMINI_3_8_LIVE, …) × 92` for the same usage.
  - Ledger: record LITE at 23:59 on Dec 9 and LIVE at 00:01 on Dec 10. Then `today()` = `DayUsage(1, 1, 0, liveInr)`.
  - Ledger: spend recorded on Nov 30 isn't in `monthSpentInr()` on Dec 1.
  - Ledger: a SHORTCUT record leaves `turns` at 0.
- [ ] **Step 2: Run, expect FAIL**
- [ ] **Step 3: Implement** the types and `PrefsTurnLedger`. Keep 62 days of entries and drop older ones on write.
- [ ] **Step 4: Run, expect PASS**
- [ ] **Step 5: Commit** `"Turn cost and a per-day turn ledger"`

### Task 3: plans, limits and remote tuning (app side)

**Files:**
- Create: `app/src/main/java/com/amit/emopal/domain/billing/Plan.kt`
- Create: `app/src/main/java/com/amit/emopal/data/billing/RemotePlanLimits.kt` (GET `<proxy>/v1/plan-limits` through `GeminiClient`'s OkHttp with the `x-emo-key` header; cached in prefs `plan_limits`)
- Test: `app/src/test/java/com/amit/emopal/domain/PlanTest.kt`, `app/src/test/java/com/amit/emopal/data/RemotePlanLimitsTest.kt`

**Interfaces:**
- Produces:
  - `enum class Plan { FREE, PLUS, PRO, MAX }`
  - `data class PlanLimits(val dailyTurns: Int, val liveTurnsPerDay: Int, val monthlyBudgetInr: Double, val webAnswersPerDay: Int, val cabinMembers: Int, val savedPlaces: Int, val fullMemory: Boolean, val priority: Boolean, val allTools: Boolean)`
  - `object PlanDefaults { fun of(plan: Plan): PlanLimits }`
  - `interface PlanLimitsSource { fun limits(plan: Plan): PlanLimits; suspend fun refresh() }`

Default values (`Int.MAX_VALUE` means unlimited):

| | dailyTurns | liveTurnsPerDay | monthlyBudgetInr | webAnswersPerDay | cabinMembers | savedPlaces | fullMemory | priority | allTools |
|---|---|---|---|---|---|---|---|---|---|
| FREE | 10 | 0 | 50.0 | 0 | 1 | 2 | false | false | false |
| PLUS | 40 | 2 | 110.0 | 5 | 4 | MAX | true | false | true |
| PRO | 150 | 8 | 360.0 | 30 | 8 | MAX | true | true | true |
| MAX | 400 | 400 | 1400.0 | 100 | MAX | MAX | true | true | true |

(Max's web answers are "unlimited (fair use)" in the spec; 100 a day is the fair-use ceiling. That's a planner's call.)

- [ ] **Step 1: Write failing tests**
  - `PlanDefaults.of` returns exactly the table above for each plan.
  - `RemotePlanLimits` parses `{"PLUS":{"liveTurnsPerDay":3}}`: PLUS gets `liveTurnsPerDay = 3` and every other PLUS field keeps its default.
  - Unknown keys are ignored. Malformed JSON keeps the last cached values.
  - With no cache and the network failing, it returns `PlanDefaults`.
- [ ] **Step 2: Run, expect FAIL**
- [ ] **Step 3: Implement.** The remote JSON is a partial override per plan, merged field by field over the defaults. `refresh()` runs at app start and at most every 6 h.
- [ ] **Step 4: Run, expect PASS**
- [ ] **Step 5: Commit** `"Plans and their limits, remotely tunable"`

### Task 4: proxy: plan-limits endpoint and telemetry fields

**Files:**
- Modify: `server/vertex-proxy/server.js`
- Modify: `server/vertex-proxy/deploy.sh` (pass `PLAN_LIMITS_JSON`; print the `bq update` command for the new columns)

**Interfaces:**
- Produces:
  - `GET /v1/plan-limits` (needs `x-emo-key`) returns `process.env.PLAN_LIMITS_JSON` parsed, or `{}`, with status 200.
  - New `TELEMETRY_FIELDS`: `plan: "string"`, `lite_turns`, `live_turns`, `reader_turns`, `shortcut_turns`, `capped_turns`, `cached_tokens`, `cost_inr` (all `"number"`).

- [ ] **Step 1:** Add a `GET /v1/plan-limits` branch before the `POST`-only check, still behind `keyMatches`. Invalid `PLAN_LIMITS_JSON` logs an error and serves `{}`.
- [ ] **Step 2: Verify locally.**
  - Start the server: `GOOGLE_CLOUD_PROJECT=x EMO_APP_KEY=$(printf 'k%.0s' {1..32}) PLAN_LIMITS_JSON='{"PLUS":{"liveTurnsPerDay":3}}' node server.js &`
  - `curl -s -H "x-emo-key: <key>" localhost:8080/v1/plan-limits` prints `{"PLUS":{"liveTurnsPerDay":3}}`. Without the key the status is 401.
- [ ] **Step 3: Commit** `"Proxy: plan-limits endpoint and per-plan telemetry fields"`. Then tell the user to run `deploy.sh` and the printed `bq update`.

### Task 5: on-device intents: safety shortcuts and the turn classifier

**Files:**
- Create: `app/src/main/java/com/amit/emopal/domain/service/OnDeviceIntents.kt`
- Test: `app/src/test/java/com/amit/emopal/domain/OnDeviceIntentsTest.kt`

**Interfaces:**
- Produces:
  - `enum class FillerCategory { GENERIC, NAVIGATE, MUSIC, SEARCH, PHOTO, PHONE }`
  - `sealed interface TurnKind { data class Command(val category: FillerCategory) : TurnKind; data object Chat : TurnKind }`
  - `object OnDeviceIntents { fun shortcut(text: String, knownPlaces: List<String>): PetCommand?; fun classify(text: String): TurnKind }`

- [ ] **Step 1: Write failing table tests** (inputs are real replay lines)

```kotlin
shortcut("मुझे नींद आ रही है।") == PetCommand.WatchMe(15)
shortcut("Mujhe neend aa rahi hai.") == PetCommand.WatchMe(15)
shortcut("अब मुझे नींद नहीं आ रही है।") == null          // negation
shortcut("नहीं-नहीं, अभी मैं ठीक हूँ।") == null
shortcut("अच्छा, अब रुक जाओ। हमारी बातें मत सुनिए।") == PetCommand.Mute(10)
shortcut("Thodi der ke liye chup ho jao yaar") == PetCommand.Mute(10)
shortcut("abhi raftaar kitni hai?") == PetCommand.CurrentSpeed
shortcut("क्या आप हमारी स्पीड भी बता सकते हैं?") == PetCommand.CurrentSpeed
shortcut("पॉज कर दो।") == PetCommand.PauseMedia
shortcut("ghar le chalo", knownPlaces = listOf("Ghar")) == PetCommand.NavigateTo("Ghar")
shortcut("Ghar le chalo aur kuch Arijit bajao", listOf("Ghar")) == null  // compound → model
shortcut("ghar le chalo", knownPlaces = emptyList()) == null
classify("Play a video of Kishore Kumar") == TurnKind.Command(FillerCategory.MUSIC)
classify("यहां से आगरा कितने किलोमीटर है?") == TurnKind.Command(FillerCategory.NAVIGATE)
classify("आज क्रिप्टो मार्केट क्रैश क्यों हुई?") == TurnKind.Command(FillerCategory.SEARCH)
classify("ek photo lo hamari") == TurnKind.Command(FillerCategory.PHOTO)
classify("आज मेरा दिन बहुत खराब निकला।") == TurnKind.Chat
classify("Main tere barabar ka hoon mere saath mazaak karega?") == TurnKind.Chat
```

- [ ] **Step 2: Run, expect FAIL**
- [ ] **Step 3: Implement** with lowercase Devanagari + Latin keyword sets per intent.
  - Shortcuts fire only on utterances of ≤ 10 words with no conjunction (`और`, `aur`, `and`, `phir`, `फिर`).
  - A negation word (`नहीं`, `nahi`, `not`, `मत` except in mute phrases) within 3 words of the sleepy keyword cancels WatchMe.
  - `classify` returns `Command` on any command keyword, otherwise `Chat`.
- [ ] **Step 4: Run, expect PASS**
- [ ] **Step 5: Commit** `"On-device safety shortcuts and command/chat classifier"`

### Task 6: LiveVoiceSession: persona and reader over Live with text input

**Files:**
- Create: `app/src/main/java/com/amit/emopal/data/ai/LiveVoiceSession.kt`
- Modify: `app/src/main/java/com/amit/emopal/data/ai/GeminiLiveProtocol.kt` (add `LiveSetup.buildTextVoice`)
- Test: `app/src/test/java/com/amit/emopal/data/ai/LiveVoiceSessionTest.kt`, extend `GeminiLiveProtocolTest.kt`

**Interfaces:**
- Consumes: `GeminiClient.openLive`, `GeminiLiveConnection.sendText/sendToolResponses/messages`, `StreamingPcmPlayer`, `TurnPricing.liveInr`
- Produces:
  - `LiveSetup.buildTextVoice(wireModelName: String, systemInstruction: String, tools: List<Tool>, voice: String, triggerTokens: Int, targetTokens: Int): JsonObject`. It's the same as `build`, but with no `realtimeInputConfig` and no `inputAudioTranscription`, and with `outputAudioTranscription` on.
  - `class LiveVoiceSession { suspend fun say(text: String, onToolCall: suspend (FunctionCallPart) -> FunctionResponsePart): LiveReply; fun appendContext(user: String, model: String); fun stopNow(); fun close() }`
  - `data class LiveReply(val transcript: String, val costs: List<TurnCost>, val firstAudioMs: Long?)`
  - `object LiveVoices { const val READER_INSTRUCTION = "You are a voice. Read the user's message aloud exactly, word for word, warmly and naturally. Never add, drop or answer anything."; const val READER_TRIGGER = 4_000; const val READER_TARGET = 1_000 }`
  - `fun LiveVoiceSession.Companion.cleanTranscript(raw: String): String`

- [ ] **Step 1: Write failing tests**
  - `buildTextVoice(...)` JSON has no `realtimeInputConfig` and no `inputAudioTranscription` key. It has `outputAudioTranscription` and `contextWindowCompression.triggerTokens == 4000` for the reader values.
  - `cleanTranscript("🧠[hi]<not en>अभी हम बत्तीस की रफ़्तार पर चल रहे हैं।✨") == "अभी हम बत्तीस की रफ़्तार पर चल रहे हैं।"`
  - `cleanTranscript("<no speech>{pause}") == ""`
  - `say()` against a fake channel delivering `ToolCall` → (tool response sent) → `Content(audio)` → `Usage` → `Content(turnComplete)` returns the cleaned transcript and one LIVE `TurnCost`, and `onToolCall` is invoked once.
  - A `Closed(1006)` before `turnComplete` makes `say()` throw `LiveNetworkException`.
- [ ] **Step 2: Run, expect FAIL**
- [ ] **Step 3: Implement.**
  - `say` sends `sendText(text, turnComplete = true)` and plays `Content` audio through a `StreamingPcmPlayer` at 24 kHz.
  - It answers `ToolCall` through `onToolCall` and returns on `turnComplete`. After a tool call with no audio yet, it waits for the next `turnComplete` (as the replay harness did), up to 6 s.
  - `appendContext` uses `sendText` with `turnComplete = false`, as a user turn then a model turn: `LiveClientMessages.text` needs a two-turn overload (add it).
- [ ] **Step 4: Run, expect PASS**
- [ ] **Step 5: Commit** `"LiveVoiceSession: Live as persona and as same-voice reader, text in"`

### Task 7: filler and cap clips in EMO's voice

**Files:**
- Create: `app/src/main/java/com/amit/emopal/data/media/FillerLibrary.kt` (PCM files in `filesDir/fillers/<LANG>_<KEY>.pcm`)
- Test: `app/src/test/java/com/amit/emopal/data/FillerLibraryTest.kt` (temp dir)

**Interfaces:**
- Consumes: `LiveVoiceSession` (reader) to record, `DriverLanguage`, `FillerCategory`
- Produces:
  - `class FillerLibrary { suspend fun ensureRecorded(); fun filler(category: FillerCategory, language: DriverLanguage): ByteArray?; fun capReached(language: DriverLanguage): ByteArray? }`
  - `object FillerCopy { val lines: Map<Pair<String, DriverLanguage>, String> }`. The keys are the `FillerCategory` names plus `"CAP"`.

Exact copy:

| key | HINDI | HINGLISH | ENGLISH |
|---|---|---|---|
| GENERIC | ठीक है… | Theek hai… | Okay… |
| NAVIGATE | रास्ता देखता हूँ… | Raasta dekhta hoon… | Finding the way… |
| MUSIC | चलाता हूँ! | Chalaata hoon! | On it! |
| SEARCH | एक सेकंड, देखता हूँ… | Ek second, dekhta hoon… | One sec, checking… |
| PHOTO | रेडी हो जाइए… | Ready ho jaiye… | Get ready… |
| PHONE | अभी करता हूँ… | Abhi karta hoon… | Doing it now… |
| CAP | आज की बातचीत की सीमा पूरी हो गई। गाना, रास्ता और नींद की निगरानी अब भी चालू है। | Aaj ki baaton ki limit poori ho gayi. Gaana, raasta aur neend ki nigrani ab bhi chalu hai. | That's today's chat limit. Music, directions and the sleepiness watch still work. |

- [ ] **Step 1: Write failing tests**
  - `FillerCopy.lines` has all 21 entries, matching the table exactly.
  - `filler(MUSIC, HINDI)` returns the bytes of `HINDI_MUSIC.pcm` when it exists, and `null` when it doesn't (no throw).
  - `ensureRecorded()` with a fake recorder writes only the missing files.
- [ ] **Step 2: Run, expect FAIL**
- [ ] **Step 3: Implement.** Recording captures the reader's PCM instead of playing it (`LiveVoiceSession` gets a `capture: Boolean` constructor flag). `ensureRecorded()` runs once on Wi-Fi or charging via WorkManager, and again when the voice setting changes.
- [ ] **Step 4: Run, expect PASS**
- [ ] **Step 5: Commit** `"Filler and daily-cap clips recorded in EMO's own voice"`

### Task 8: TurnPlanner, LiveBudget and the hybrid engine

**Files:**
- Create: `app/src/main/java/com/amit/emopal/domain/billing/LiveBudget.kt`
- Create: `app/src/main/java/com/amit/emopal/domain/service/TurnPlanner.kt`
- Create: `app/src/main/java/com/amit/emopal/data/ai/HybridConversationEngine.kt` (session loop moved from `GeminiTextConversationEngine.TextSession`: STT, follow-up window, `turnLock`, media hand-back, `executeTool`)
- Modify: `app/src/main/java/com/amit/emopal/data/ai/ConversationEngineRouter.kt` (order: hybrid → on-device; `EMO_ENGINE=live` in `local.properties` keeps the old Live engine for debugging)
- Modify: `app/build.gradle.kts` (`EMO_ENGINE` BuildConfig field, default `"hybrid"`)
- Delete: `app/src/main/java/com/amit/emopal/data/ai/GeminiTextConversationEngine.kt` once Hybrid replaces it. ElevenLabs leaves the conversation path; the fallback voice is platform TTS.
- Test: `app/src/test/java/com/amit/emopal/domain/LiveBudgetTest.kt`, `TurnPlannerTest.kt`, `app/src/test/java/com/amit/emopal/data/ai/HybridSessionTest.kt`

**Interfaces:**
- Consumes: Tasks 1–3, 5–7
- Produces:
  - `object LiveBudget { const val LIVE_TURN_EST_INR = 0.95; fun allowLive(limits: PlanLimits, today: DayUsage, monthSpentInr: Double, dayOfMonth: Int, daysInMonth: Int): Boolean; fun turnAllowed(limits: PlanLimits, today: DayUsage): Boolean }`
  - `sealed interface TurnRoute { data class Shortcut(val command: PetCommand); data object Capped; data class Lite(val category: FillerCategory); data object Live }`
  - `class TurnPlanner { fun route(text: String, limits: PlanLimits, today: DayUsage, monthSpentInr: Double, date: LocalDate, knownPlaces: List<String>): TurnRoute }`

`allowLive` rule (not determined by the tests alone):

```kotlin
if (limits.liveTurnsPerDay == 0 || today.liveTurns >= limits.liveTurnsPerDay) return false
val daysLeft = daysInMonth - dayOfMonth + 1
val dailyAllowance = (limits.monthlyBudgetInr - (monthSpentInr - today.inr)) / daysLeft
return today.inr + LIVE_TURN_EST_INR <= dailyAllowance
```

- [ ] **Step 1: Write failing tests**
  - LiveBudget, Plus on day 1 with nothing spent: `allowLive` is true. With `today.liveTurns = 2`: false.
  - LiveBudget, Plus on day 10 with ₹100 spent this month: false (allowance ₹0.48).
  - LiveBudget, Free: always false.
  - LiveBudget, `turnAllowed` is false at `today.turns == limits.dailyTurns`.
  - TurnPlanner, "मुझे नींद आ रही है" while capped → `Shortcut(WatchMe(15))`. Shortcuts beat the cap.
  - TurnPlanner, "Play a video of Kishore Kumar" → `Lite(MUSIC)`.
  - TurnPlanner, "आज मेरा दिन बहुत खराब निकला।" → `Live` on Pro day 1, `Lite(GENERIC)` on Free, `Capped` at the cap.
  - HybridSession, Lite route: the filler clip plays before `chat.send` returns. The reply goes to `reader.say`, then `persona.appendContext(user, reply)`. The ledger gets `[LITE, READER]` costs.
  - HybridSession, Live route: `persona.say(text, executeTool)`, then `chat.appendHistory(user, transcript)`, then the ledger records LIVE.
  - HybridSession, Capped: the cap clip plays and no model is called. A shortcut command still runs.
  - HybridSession, **persona throws `LiveNetworkException` on a Live route** → the same text is answered by the Lite path in the same turn, and the persona is reopened lazily on the next Live route.
  - HybridSession, reader fails → `SpeechOutput.say(reply)` (platform TTS).
- [ ] **Step 2: Run, expect FAIL**
- [ ] **Step 3: Implement.**
  - The persona `LiveVoiceSession` uses `PersonaPrompt.build(ctx) + LIVE_VOICE_NOTES` and `PetTools.toolFor(limits)` (Task 9). The persona keeps the `webSearch` function rather than Live's built-in Google Search, so the daily web-answer limit can be enforced (planner's call; the spec listed built-in search as a cost cut, and the saving is small at ~1% of turns). It opens at session start when `limits.liveTurnsPerDay > 0`, otherwise on first need.
  - The reader opens at session start.
  - The chat uses `PRIORITY_CHAIN` when `limits.priority`, else `LITE_CHAIN`.
  - Shortcut replies speak the command's result text through the reader, or platform TTS when capped.
  - Session telemetry adds the Task 4 fields.
- [ ] **Step 4: Run, expect PASS**
- [ ] **Step 5: Commit** `"Hybrid engine: per-turn routing between flash-lite and Live behind one voice"`

### Task 9: plan-gated tools and features

**Files:**
- Modify: `app/src/main/java/com/amit/emopal/data/ai/PetTools.kt`
- Create: `app/src/main/java/com/amit/emopal/domain/billing/FeatureGate.kt`
- Modify: `HybridConversationEngine.executeTool`, `presentation/cabinmembers/EnrollMemberViewModel.kt`
- Test: `app/src/test/java/com/amit/emopal/domain/FeatureGateTest.kt`, extend `GeminiWireFormatTest.kt`

**Interfaces:**
- Produces:
  - `PetTools.toolFor(limits: PlanLimits): Tool`
  - `PetTools.FREE_TOOL_NAMES: Set<String>` = `playMusic, pauseMedia, nextTrack, playMyUsual, navigateTo, showMap, closeScreen, takePhoto, showPhoto, express, muteMe, watchMe, stopWatching, currentSpeed, identifySelf, savePlace`
  - `sealed interface Gate { data object Allowed : Gate; data class Denied(val toolResult: String) : Gate }`
  - `object FeatureGate { fun check(command: PetCommand, limits: PlanLimits, today: DayUsage, savedPlaces: Int): Gate; fun canEnroll(limits: PlanLimits, members: Int): Boolean }`

- [ ] **Step 1: Write failing tests**
  - `toolFor(FREE)` declares exactly `FREE_TOOL_NAMES`. `toolFor(PLUS)` declares all 41.
  - `check(WebSearch, PLUS, today.webAnswers = 5)` → `Denied("Daily web answers are used up for today. Tell the driver kindly; they reset at midnight.")`
  - `check(SavePlace, FREE, savedPlaces = 2)` → `Denied("Saved places are full on this plan. Tell the driver kindly.")`
  - `check(RememberPreference, FREE, …)` → `Denied` for the same reason (`fullMemory = false`).
  - `check(WatchMe, FREE, any)` → `Allowed`.
  - `canEnroll(PLUS, 4)` = false, `canEnroll(MAX, 1000)` = true.
- [ ] **Step 2: Run, expect FAIL**
- [ ] **Step 3: Implement.**
  - `executeTool` checks `FeatureGate` before emitting `Requested`, and returns `Denied.toolResult` as the tool's `result` so the model explains.
  - A `WebSearch` that runs records `webAnswer = true`.
  - The enroll screen shows "Your plan recognises up to N people. See plans to add more." and a button to the Plans screen (Task 11).
- [ ] **Step 4: Run, expect PASS**
- [ ] **Step 5: Commit** `"Plan-gated tools, web answers, memory and cabin members"`

### Task 10: Play Billing entitlements

**Files:**
- Modify: `gradle/libs.versions.toml`, `app/build.gradle.kts` (add `com.android.billingclient:billing-ktx`, the latest stable from the Play Billing release notes)
- Create: `app/src/main/java/com/amit/emopal/domain/ports/Entitlements.kt`
- Create: `app/src/main/java/com/amit/emopal/data/billing/PlayBillingEntitlements.kt`
- Modify: `presentation/settings/SettingsScreen.kt` (debug-only "Plan override", `BuildConfig.DEBUG`)
- Test: `app/src/test/java/com/amit/emopal/data/PlanForPurchasesTest.kt`

**Interfaces:**
- Produces:
  - `interface Entitlements { val plan: StateFlow<Plan>; suspend fun refresh(); suspend fun products(): List<PlanOffer>; fun launchPurchase(activity: Activity, offer: PlanOffer) }`
  - `data class OwnedSub(val productId: String, val state: Int /* Purchase.PurchaseState */, val acknowledged: Boolean)`
  - `data class PlanOffer(val plan: Plan, val yearly: Boolean, val formattedPrice: String, val offerToken: String)`
  - `fun planFor(subs: List<OwnedSub>, cachedPlan: Plan?, cachedAt: Long?, now: Long, refreshFailed: Boolean): Plan`

Product ids: `emo_plus`, `emo_pro`, `emo_max`, each with base plans `monthly` and `yearly`. Prices in the Play Console per the spec: ₹299/₹2,499, ₹999/₹7,999, ₹3,999/₹31,999. Creating the products is a user step.

- [ ] **Step 1: Write failing tests**
  - `[emo_plus PURCHASED]` → PLUS.
  - `[emo_plus, emo_pro both PURCHASED]` → PRO.
  - `[emo_max PENDING]` → FREE.
  - `[]` with `refreshFailed = false` → FREE (expired or refunded).
  - `refreshFailed = true`, cachedPlan PRO, 71 h old → PRO. At 73 h old → FREE.
- [ ] **Step 2: Run, expect FAIL**
- [ ] **Step 3: Implement.**
  - `refresh()` runs on app start and `onResume`, using `queryPurchasesAsync(SUBS)`.
  - Unacknowledged PURCHASED subscriptions are acknowledged.
  - Every successful refresh caches the plan and its time.
  - `plan` feeds `PlanLimitsSource.limits(plan)` everywhere it's used.
- [ ] **Step 4: Run, expect PASS**
- [ ] **Step 5: Commit** `"Play Billing entitlements with a 72h offline grace"`

### Task 11: Plans screen

**Files:**
- Create: `app/src/main/java/com/amit/emopal/presentation/plans/PlansScreen.kt`, `PlansViewModel.kt`
- Modify: `presentation/settings/SettingsScreen.kt` (a "Plans" row), `presentation/home/HomeScreen.kt` (a capped banner "Today's chats are used up. Music, directions and the sleepiness watch still work. See plans")
- Test: `app/src/test/java/com/amit/emopal/presentation/PlansViewModelTest.kt`

**Interfaces:**
- Consumes: `Entitlements`, `PlanLimitsSource`
- Produces: `PlansUiState(current: Plan, yearly: Boolean, cards: List<PlanCard>)`, `PlanCard(plan, price: String, rows: List<String>)`

- [ ] **Step 1: Write failing tests**
  - Cards come in the order FREE, PLUS, PRO, MAX. The price uses `PlanOffer.formattedPrice` and falls back to the spec prices ("₹299 / month" …).
  - Toggling yearly switches to the yearly offers.
  - The current plan's card is marked current and has no buy button.
  - No card text contains "Live", "lite", "Gemini" or "model".
- [ ] **Step 2: Run, expect FAIL**
- [ ] **Step 3: Implement.** The rows are the user-facing feature table in the spec, word for word. The card's conversations-per-day row reads from `PlanLimitsSource`, so remote tuning shows up.
- [ ] **Step 4: Run, expect PASS**
- [ ] **Step 5: Commit** `"Plans screen and the daily-cap banner"`

### Task 12: on-device verification

- [ ] **Step 1:** `./gradlew :app:installDebug`. Set the plan override to PRO and the drive override to moving.
- [ ] **Step 2:** Say each line. Expected logcat `HybridEngine` route lines:
  - "मुझे नींद आ रही है" → `route=Shortcut WatchMe`, and the watch starts.
  - "गाना चलाओ" → `route=Lite MUSIC`, the filler plays within 300 ms, then the reply in the same voice.
  - "आज मेरा दिन बहुत खराब निकला" → `route=Live`, first audio under 1 s.
  - "अब मुझे नींद नहीं आ रही है" → not a shortcut.
- [ ] **Step 3:** Set the plan override to FREE and make 11 non-shortcut requests. The 11th plays the cap clip. "नींद आ रही है" still starts the watch.
- [ ] **Step 4:** Turn on airplane mode in the middle of a Live turn. EMO answers via the fallback path or reports no network; it never goes silent.
- [ ] **Step 5:** Pull the ledger and the telemetry row. Check that ₹ per turn is within 20% of the replay figures (lite + reader ≈ ₹0.19, Live ≈ ₹0.95 or less).
- [ ] **Step 6:** Commit any fixes. Report the measured numbers to the user.
