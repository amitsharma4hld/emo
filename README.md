# EMO: a Hinglish co-driver built on Gemini Live

**Build with Google Gemini, prototype round.** EMO is an Android companion for India's drivers. It
talks back in Hinglish over the car's Bluetooth, acts on what it hears (Google Maps navigation,
nearby petrol pumps and dhabas, music, photos), and watches for sleepiness through the front
camera, telling the driver to pull over in their own language.

- **Install:** [EMO-prototype.apk](https://github.com/amitsharma4hld/emo/releases/tag/prototype-v1) (Android 7.0+)
- **How it's built:**
  - Gemini Live (`gemini-3.8-live`) on Vertex AI, through a Cloud Run proxy ([`server/vertex-proxy`](server/vertex-proxy)), so no key sits in the app for Gemini.
  - Function calling drives Maps, Places, music, the camera and EMO's face.
  - MediaPipe face landmarks run on the phone for the sleepiness watch and cabin members.
  - Google Maps Platform (Places, Routes) for nearby search and trip estimates.
- **Measured, not estimated:** every session's latency, barge-in and token cost is recorded on the
  phone (Settings › Usage & cost) and checked against the project's Vertex AI bill; see
  `scripts/live_report.py`.
- **Code to start with:** `data/ai/GeminiLiveConversationEngine.kt` (the Live session),
  `data/ai/PetTools.kt` (the tools Gemini can call), `domain/service/DrowsinessAssessor.kt` and
  `SleepinessCoach.kt` (the sleepiness watch).

The rest of this README describes the original app architecture EMO grew out of.

---

# EmoPal — an EMO-style virtual pet for Android

A desktop-companion pet: a face made of two animated eyes, four needs that drain in real time,
and a handful of care actions. Built as a Clean Architecture + MVVM reference you can extend.

**Stack:** Kotlin, Jetpack Compose (Material 3), Hilt, Room, Coroutines/Flow, WorkManager, KSP.
minSdk 24, targetSdk 34.

---

## 1. Layering, and why it's shaped this way

```
presentation/     Compose UI + ViewModel        →  knows domain
   ↓ (calls use cases, observes StateFlow)
domain/           models, services, use cases   →  knows nothing (pure Kotlin)
   ↑ (implements PetRepository)
data/             Room, mappers, repository     →  knows domain
```

The arrow that matters is the one pointing *up* from `data` to `domain`. `PetRepository` is
**declared in the domain and implemented in data**. That's dependency inversion, and it buys three
concrete things:

1. **The rules are testable without Android.** `NeedDecayCalculatorTest` proves "12 hours passed"
   behaviour as plain JVM unit tests — no emulator, no Robolectric, milliseconds to run.
2. **Storage is swappable.** Moving to DataStore, or adding a cloud sync, touches `data/` only.
3. **Nothing leaks.** `PetEntity` stores cooldowns as a JSON string because SQLite likes flat
   columns. The domain's `Pet` holds a `Map<ActionType, Long>` because rules like maps. Neither
   forces a compromise on the other, and mappers are the one place the two meet.

A common shortcut is to have the ViewModel talk to the DAO directly. It works until the second
entry point exists — a widget, a notification action, a Wear tile — and then the balance logic gets
copy-pasted and drifts. Use cases exist so there is exactly one implementation of "what feeding
does."

## 2. The single most important design decision: decay is lazy, not ticked

The obvious way to build a virtual pet is a `Service` or a `Handler` that decrements needs every
minute. Don't. On modern Android that approach is wrong in both directions:

- While the app is open it burns battery for state nobody is reading.
- While the app is closed Doze kills it, so the pet is *frozen* exactly during the long absences
  that are supposed to matter most.

Instead, the pet stores `lastUpdatedAt` and current state is computed as a **pure function of
(stored state, elapsed time)**:

```kotlin
needs = decayCalculator.decay(pet.needs, now - pet.lastUpdatedAt, pet.isSleeping)
```

`SyncPetStateUseCase` applies that and saves. It's called on app start, on a 30-second UI ticker,
before every action, and from the background worker. Four callers, one formula — they cannot
disagree. Being closed for 8 hours and being open for 8 hours produce identical results.

Two balance decisions live in the calculator:

- **Offline time is capped at 12 hours.** Neglect should sting, not be fatal. A pet at zero on
  every meter after a holiday is how you get an uninstall.
- **Sleep is a different rate table, not a paused one.** Energy climbs, hunger still falls slowly.

## 3. Mood is derived, never stored

`MoodEngine` recomputes mood from needs on every read. Storing a `mood` column would let the
database drift out of sync with the values that produced it — a classic denormalisation bug.

It uses **priority rules, not an average**. A pet that is starving *and* bored should read as
HUNGRY, because mood's real job is telling the user which button to press. Averaging into a single
"happiness" score destroys exactly that signal. The order is:

```
SLEEPING → EXHAUSTED → HUNGRY → GRUBBY → BORED → SAD → DELIGHTED → CONTENT
```

## 4. State flow through the UI

```
Room Flow → Repository (maps to domain) → ObservePetUseCase
          ↘ combine with interactions + transient UI state
            → HomeUiState → collectAsStateWithLifecycle → HomeScreen
```

- **Room is the single source of truth.** Actions write to the DB; the screen updates because it
  observes the same table. No manual cache invalidation, no "update the UI *and* save."
- **`HomeUiState` is presentation-shaped** — percent ints, `enabled` booleans, caption strings.
  The composables contain no business logic, which is what makes them previewable.
- **`HomeRoute` vs `HomeScreen`.** The route owns the ViewModel; the screen is a pure function of
  state. Only the route needs Hilt, so the screen can be previewed and tested standalone.
- **`SharingStarted.WhileSubscribed(5_000)`** keeps the flow warm across a rotation and drops it
  shortly after the screen leaves — the standard compromise between `Eagerly` (leaks work) and
  `Lazily` (re-queries on every rotation).
- **Transient state is separate.** Snackbar messages and reaction cues live in a `MutableStateFlow`
  inside the ViewModel and are cleared via intents, so they don't survive into the database or
  replay on rotation. `ReactionEvent` carries an id so two identical reactions are distinct events.

## 5. The face

`EmoFace` draws everything on a Compose `Canvas` — no sprite sheets. A mood maps to an `EyeSpec`
(openness, curve, tilt); those three floats are animated with `animateFloatAsState`, so transitions
between moods are interpolated for free and a new mood costs one `when` branch.

Layered animation, in order of subtlety: a slow idle bob (so the face never reads as a static
image), randomised blinks (a metronome blink is the fastest way to look mechanical), and a
squash-bounce triggered by `reaction.id`.

Visual brief: the pet is a small glowing device on a desk at night. Near-black indigo shell, and the
only real light in the UI comes from the face itself. Everything else — hairline meters, monospace
micro-labels, flat buttons — stays deliberately quiet so the face is the one memorable element.

## 6. Background reminders

`CareReminderWorker` owns **no rules**. It calls the same `SyncPetStateUseCase` the UI calls, asks
the same `MoodEngine` what the result means, and only decides whether it's worth interrupting
someone for. A periodic worker every 3 hours, enqueued with `KEEP` — using `REPLACE` on every cold
start would reset the period forever and the reminder would never fire.

`Notifier` wraps the platform APIs so the worker's logic stays unit-testable. Notification
permission is requested once and nothing is gated on the answer.

## 7. What to build next

- **Rooms/backgrounds and accessories** bought with `affection` — the model already tracks it.
- **A Glance widget**: it can call `PerformActionUseCase` directly. This is the payoff for putting
  the rules in a use case instead of the ViewModel.
- **TTS chatter** on mood change, behind a `SpeechEngine` interface in the domain.
- **CameraX face detection** to make the eyes track the user — the `EyeSpec` already carries tilt,
  so it becomes an extra input to the same drawing code.
- **A migration** the first time the schema changes: `exportSchema = true` is already set, so
  commit `app/schemas/` to git and write a `Migration` rather than reaching for
  `fallbackToDestructiveMigration()`.

## Running it

Open in Android Studio (Koala or newer for AGP 8.5 / Kotlin 2.0), let Gradle sync, run.
Unit tests: `./gradlew test`.

---

# Part 2 — The AI companion layer

Added: a live voice companion (Gemini Live, with an on-device Gemma fallback), cabin perception via
the front camera, driver-attention nudges, media and capture control, and expression mirroring.

## Three corrections before you build

**1. EmoPal cannot run on your car's screen.** Android Auto only projects apps in the navigation,
media, messaging, POI and IOT categories. An animated pet is none of those and won't be certified.
What works today is what `SystemMediaControls` does: the phone stays on the dash mount running
EmoPal, and when the pet starts a song it plays through Spotify or YouTube Music — which *is* an
Auto media app, so the track shows up on the car's screen. "Sync with my car" in practice means
"control other apps on this phone, whose audio the car is already playing."

**2. Video to a moving driver is out.** Playing a YouTube video on a dash-mounted screen while
driving is distracted driving under the Motor Vehicles Act and Play policy treats it the same way.
`DriveModePolicy` turns a video request into audio while moving and tells the model why, so Gemini
offers the alternative in its own voice instead of the app throwing an error. Parked, video is fine.

**3. One minute of lost focus is far too late.** Distraction research puts the risk threshold at
about two seconds of eyes-off-road. But alerting every two seconds gets the app muted, so
`AttentionMonitor` escalates: 3s → the face silently turns toward the road; 6s → one short spoken
line and a 30s cooldown; 1.2s of closed eyes → an urgent line on a shorter cooldown.

And the honest framing: a phone camera on a dash mount is a **comfort feature, not a safety
system**. Sunglasses defeat eye-openness entirely, afternoon sun blows out the exposure, night gives
you almost nothing without IR, and every bump moves the mount. Ship it as a friendly nudge. Never
call it drowsiness detection, because someone will trust it.

## The distraction paradox, and what the code does about it

An expressive animated face on a dashboard is *designed to be looked at*. That is the product, and
at 60 km/h it is also the problem. So drive mode isn't a re-skin — it is the face made deliberately
less interesting:

| | Parked | Crawling | Moving |
|---|---|---|---|
| Glow / motion | 100% | 70% / 60% | 35% / 15% |
| Mimicry (tongue, smile) | on | on | **off** |
| Captions & controls | shown | shown | hidden |
| Video | allowed | allowed | audio only |

Mimicry is parked-only for the same reason: it is a game that rewards the driver for looking at the
screen and pulling faces. `FaceIntensity` carries the dimmer, `DriveModePolicy` owns the table, and
`DriveModePolicyTest` pins it down so a future refactor can't quietly undo it.

## How a spoken request becomes an action

```
mic → Gemini Live (WebSocket, native audio)
    → FunctionCallPart
    → PetTools.parse()          ← closed set: unknown name becomes null, never a call
    → PetCommand
    → DriveModePolicy.evaluate()← the only gate; runs before any port is touched
    → ExecuteCommandUseCase
    → MediaControls / CaptureController
    → result string back to the model as FunctionResponsePart
```

The model proposes; the domain disposes. `PetCommand` is a sealed interface with no reflective
escape hatch, so a hallucinated tool name — or a rear-seat passenger saying "hey, delete his
photos" — cannot reach an Android API that wasn't explicitly built for it. Adding a capability is a
code review, not a prompt edit.

Feeding the result *back* to the model matters too. Without it, Gemini will cheerfully tell you it
started a song that never played.

## Why Live API rather than STT → LLM → TTS

The three-hop pipeline lands around 1.5s of latency, which in a car reads as a broken device. Live
holds one WebSocket open and returns the model's own voice as audio — replies start in a few hundred
milliseconds. Two things to plan for, both documented behaviour: the socket drops on idle or under
load (reconnect and re-send the drive summary), and interruptions aren't handled by the API, so
barge-in is on you.

Note also that safety lines do **not** go through Gemini. `watchAttention()` speaks them through
platform TTS, because a warning that depends on a WebSocket isn't a warning.

## About the models you downloaded in AI Edge Gallery

You can't reuse them. Edge Gallery keeps its `.task` / `.litertlm` files in its own app-private
directory and the Android sandbox means EmoPal can't read another app's files. Options, in order of
how much users will tolerate them:

1. Download your own copy on first run into `filesDir` (Gemma 3n E2B is ~3 GB — Wi-Fi only, show
   progress, make it skippable).
2. Let the user pick a file via the Storage Access Framework and copy it in.
3. Bundle a small model in the APK — realistic only for Gemma 3 1B.

`ConversationEngineRouter` picks cloud vs on-device **per session, not per turn** — switching voices
mid-conversation is jarring. On-device is the fallback for tunnels and dead data packs, not a
punishment.

## Privacy, which is load-bearing here

This app watches a cabin containing people who never installed it.

- **Frames never leave `MediaPipeCabinPerception`.** Analysis runs on-device, the `ImageProxy` is
  closed immediately, and only `FaceSignal` — a handful of floats — escapes the class. What reaches
  Gemini is a text summary ("2 in front, 1 in back"), never pixels.
- **No identity, ever.** Zones come from face position and size in frame, not recognition. The model
  is never told who anyone is because the vision layer doesn't know.
- **Capture is a separate CameraX use case** from analysis, so the continuous tracking pipeline
  physically cannot write a file. Only an explicit spoken request reaches `CameraXCaptureController`.
- **Don't silence the shutter, don't hide the recording indicator**, and have the pet announce a
  capture *before* it happens. Rear-seat passengers didn't agree to be filmed by a toy on the
  dashboard, and a silent shutter is illegal in several jurisdictions.
- The camera + microphone foreground service types force a persistent visible indicator. That's
  correct: a pet that can see and hear the cabin should never be able to do so invisibly.

## Mimicry: how the tongue works

MediaPipe Face Landmarker returns 52 ARKit-style blendshapes per face, and `tongueOut` is one of
them — that's the whole feature, on-device, for free. ML Kit Face Detection can't do this; it gives
you smile and eye-open probabilities but no tongue, which is why the vision layer uses Landmarker.

Caveat to test on your device before building UI on it: `tongueOut` is the least reliable score in
the set and reads near zero on many phones. `tongueScore()` falls back to a jaw-open-without-smile
heuristic so the feature degrades instead of silently never firing.

`MimicryMapper` mirrors the *closest* face, not the driver's specifically — parked, whoever leans in
to pull a face is the one playing.

## What still needs your hands

- `firebase.google.com` project + `google-services.json` in `app/`. **App Check is enforced on AI
  Logic by default since July 2026** — debug provider locally, Play Integrity in release, or every
  call 403s.
- Download `face_landmarker.task` into `app/src/main/assets/`.
- `recordClip()` is the one deliberate stub: `VideoCapture` needs a bound lifecycle, and recording
  cabin *audio* raises consent questions photos don't. Wire it in `DriveModeScreen` behind an
  explicit toggle.
- `FaceSignal.ROAD_YAW_CENTER` and `DRIVER_SIDE_X` are hard-coded and therefore wrong in half of all
  cars. Build a 10-second calibration screen: "look at the road", capture the yaw, store it.
- Wake word. "Hey Sarthi" hands-free activation is wired end-to-end via `SherpaWakeWordDetector`
  (sherpa-onnx keyword spotter, `data/wakeword/`) — no confidence threshold on top of the raw
  keyword hit yet, and the mic handoff between it and the Gemini Live session's own `AudioRecord`
  isn't guarded by an explicit mutex, just sequential suspend calls.
- Thermal budget. Face tracking at 6 fps + an open WebSocket + charging on a hot dashboard will
  throttle. Test a real two-hour drive before you trust any of the numbers in here.

---

# Part 3 — Character, memory, and the co-driver

Added: a real emotion engine with an idle sleep/wake arc, voice games with app-kept score, a
relationship layer with a few quiet milestones, drive personas, memory you can see and delete,
navigation and named places, city and long-drive callouts, and spoken reminders.

The organising rule didn't change: **the model decides what EMO wants to say; the app decides what
EMO is allowed to do.** Every feature below is a new `PetCommand` behind `PetTools.parse()` or a
new `DrivingEvent` on the bus — nothing here is a prompt edit that a passenger could talk around.

## Emotion is a state machine, not an adjective

`Mood` grew from three values to fifteen, but the interesting change is in `EmoBrain`: a mood
now has a *lifetime*. `SURPRISED` is gone in eight seconds; `PLAYFUL` sits for five minutes;
`CONCERNED` for one. Nothing decays on a coroutine timer any more — `tick(driving)` is a pure
function of (inputs, elapsed time) driven by the ViewModel's existing 30-second ticker, which is
what lets `EmoBrainTest` fast-forward twenty-five minutes of silence in a millisecond.

Three inputs, deliberately kept apart:

- `reportMood(Emotion)` — the model heard how the *human* feels. Extended with `bored`,
  `confused`, `angry`, and two that are about how they treated EMO: `affectionate` (→ `SHY`) and
  `rude` (→ `ANNOYED`). A bored human gets a `PLAYFUL` pet, not a bored one.
- `feel(Mood)` — the *app* knows something: the drive started (`EXCITED`), a game began
  (`PLAYFUL`), someone got in (`CURIOUS`), the driver's eyes are off the road (`CONCERNED`).
- `tick()` — time. Parked and ignored: `BORED` at 8 min, `SLEEPY` at 15, `ASLEEP` at 25. Any
  interaction (tap, wake word, speech) snaps it awake through `SURPRISED`, and `wakeUps` fires so
  the ViewModel can play a yawn and hand the model the "you were dozing" opener.

The one rule with a safety edge: **EMO never dozes while the car is moving.** Closed eyes on a
dashboard are exactly the wrong signal at 80 km/h, so the moving-and-quiet state is `FOCUSED` —
steady, dim, minimal — and any doze in progress ends the moment the car rolls.

The mood reaches the voice, not just the face. `Mood.voiceHint` goes to the model as ambient
context on every change ("Your mood right now: dry and short, but never actually mean"), because
a sulking face over a chipper voice reads as a bug. `EmoFace` reads the mood too: glow colour by
family (blush / cyan / amber / dim teal), idle-bob tempo, and blink cadence — `SLEEPY` does the
long heavy-lidded blink, `ASLEEP` doesn't blink at all.

## Games: the model hosts, the app keeps score

A model streaming audio for twenty turns will lose count. So `GameController` holds the one game
in progress and its tally, and the model gets three tools: `startGame` (returns the hosting rules
for that game — the car-safety constraints, not an explanation of trivia), `recordRound`, and
`endGame` (returns the final score to announce). Six games, all ears-only: 20 Questions, Trivia,
Would You Rather, Rapid Fire, Story Building, Guess the Song. A game doesn't outlive the drive it
was played on, and a stale one (30 min untouched) is quietly dropped.

## Relationship level and milestones — subtle on purpose

`CompanionJournal` is a row of counters; `RelationshipLevel.from(stats)` derives one of four
levels from it, never stored. Nothing is gated on it and it's never shown as a number — its only
job is `toneHint` in the system prompt, so EMO is a little more familiar after fifty drives than
after one. `Achievement.check(stats)` is a pure function diffed against what's already unlocked,
so an event can't double-unlock and a missed one is caught next time. An unlock is announced once,
in passing, in the model's voice ("that's our first night drive, by the way"); the full list lives
on the memory screen as a small shared history.

## Drive personas

`DrivePersona` — Chill, Companion, Road Trip, Focus — is one enum with one number that matters:
`initiativeScale`, which stretches or shrinks the `InitiativeEngine`'s two "let's not be a pest"
windows. It never touches the hard gates: a phone call blocks in every mode. `FOCUS` blocks
outright, including the background nudge notification. Set by voice (`setDriveMode`) or from
settings, persisted, and pushed into a live session as a context update so a mode switched from
the settings screen mid-drive takes effect immediately.

## Memory v2: visible, deletable, and not gated on a name

`MemoryFactEntity.personId` is now nullable. A driver alone in the car who never introduced
themselves still gets "likes Arijit Singh" remembered (`rememberPreference`), grouped into five
coarse categories a person can scan. Every fact, named place and milestone is listed on the
**What EMO remembers** screen (Settings → Open) with per-item delete and a confirmed
"Forget all"; and `forget(topic)` does the same by voice — "forget what I said about my project"
deletes every fact mentioning it and reports the count. A memory the user can't see is
surveillance; this screen is the privacy promise made visible.

## Navigation is a voice layer, not a map

`IntentNavigationLauncher` uses Google Maps' public intents (`google.navigation:q=` starts
turn-by-turn without a tap; `geo:0,0?q=` opens a nearby search) — no API key, no SDK, no map
drawn by this app, and the manifest `<queries>` block that Android 11+ needs for
`resolveActivity` to be honest. "Take me home" resolves through `PlaceMemory` first; a bare
place word (home, office, ghar…) with no saved address is refused with a hint to ask for one,
because sending "home" to a maps app as a literal search is how you navigate to a furniture shop.

Two callouts come from `PublishDrivingEventsUseCase`: `EnteredRegion` (city-level only, from the
platform `Geocoder`, subscribed only while moving, first reading skipped because that's where we
already are) and `LongDrive` at 60/120/180 minutes of one continuous drive — the closest thing to
a safety feature in here, a chai-break suggestion at the hour rather than a lecture. Both honour a
mute; the region one also honours Focus mode.

## Reminders

"Remind me in twenty minutes" is a WorkManager one-shot (survives the app being swiped away;
no exact-alarm permission needed for "roughly on time") that speaks through platform TTS if EMO
is still open and posts a notification either way.

## Schema

Database version 7: `memory_fact` gains a nullable `personId` and a `category`; new tables
`companion_stats`, `achievement`, `place`. Still on `fallbackToDestructiveMigration()` — the
first shipped build is the moment to switch to real migrations.

## Tests

`EmoBrainTest` covers the lifetimes and the idle arc; `RelationshipTrackerTest` the counters,
night-drive rule and once-per-day counting; `InitiativeEngineTest` the persona windows;
`ExecuteCommandUseCaseTest` games, personas, navigation resolution, reminders and forgetting.
