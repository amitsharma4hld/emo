# Stitch Restyle Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Restyle EMO's screens to match the Google Stitch export before the 2026-12-18 finale, without changing behaviour.

**Architecture:** First a theme update (colours, bundled fonts, shapes) plus a small set of shared composables. Then each screen gets a visual-only restyle in its own commit. ViewModels, state and navigation stay untouched.

**Tech Stack:** Jetpack Compose with Material 3 (BOM 2024.09.02), Kotlin, Hilt.

**Spec:** `docs/superpowers/specs/2026-12-17-stitch-restyle-design.md`
**Design source:** `~/Downloads/stitch_migrated_copy_of_emo_assistant_main_interface/*/code.html`

## Global Constraints
- Colours copy the Stitch tokens exactly: background `#0B0E14`, surface `#10131A`, surface-container-low `#191C22`, surface-container `#1D2026`, surface-container-high `#272A31`, primary-container `#6EE7CC`, on-primary `#00382E`, secondary-container `#244E44`, on-surface `#E1E2EB`, on-surface-variant `#BCCAC4`, outline-variant `#3D4945`, error `#FFB4AB`, tertiary-container `#FFCA79`.
- Corner radii: 10dp by default, 12dp medium, 16dp cards, 24dp large, full for pills.
- Fonts are bundled in `res/font`, with no network fetch: Wix Madefor Display (headings), Instrument Sans (body and labels), Source Code Pro (numbers).
- No ViewModel, navigation or engine changes. Every value shown on screen comes from existing state. No Stitch sample data.
- Keep EmoFace's drawing as it is. Only the surroundings change.
- Each task is its own commit. No Claude attribution line in commit messages.

## Review Focus
- Long names, emails and Hindi text in rows and pills must wrap or ellipsize, never crush (the Focus/Max bug class). Check on the phone with "कृष्ण भवन सैनी खेड़ा गुड़गांव" in Memory and the email in Settings.
- The foldable's cover screen (948×1048, CoverHomeScreen) must still render. Check it after the theme change.
- The system back paths from e29f264 still work (Settings → face, Add photos → list).
- A Live conversation still opens after the Home task (EngineRouter log `EMO_ENGINE=live … liveAvailable=true`).
- Debug-only sections (Plan override) still appear only in debug builds.

Visual tasks have no meaningful unit test. Each one is verified by `:app:compileDebugKotlin`, `:app:testDebugUnitTest` staying green, and a screenshot on the phone compared against the Stitch screen.

---

### Task 1: Theme and shared components
**Files:** modify `presentation/theme/Color.kt`, `presentation/theme/Theme.kt`. Create `res/font/*.ttf` and `presentation/components/EmoUi.kt`. Add `material-icons-extended` to `libs.versions.toml` and `app/build.gradle.kts`.
**Produces (EmoUi.kt):**
- `EmoTopBar(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {})`
- `SectionCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit)`: a surface-container-low card with a 16dp radius and an outline-variant border
- `SettingRow(title: String, subtitle: String?, icon: ImageVector?, trailing: @Composable () -> Unit)`
- `SectionLabel(text: String)`: label-sm caps in on-surface-variant
- `EmoPill(text: String, icon: ImageVector?, emphasis: Boolean = false)`
- [ ] Download the three font families from the google/fonts GitHub repo into `res/font`, with lowercase names
- [ ] Map the Stitch type scale onto M3 `Typography`: display, headline, title, body and label roles
- [ ] Build, install, and take screenshots of home and the cover screen. Commit.

### Task 2: Settings, matching `emo_settings`
- [ ] Group the sections into SectionCards with SettingRows (icons and trailing Switch/"Open"). Show the account row with an initial avatar. Keep FlowRow chips. Keep the debug plan override.
- [ ] Build, take a screenshot, and walk the back path. Commit.

### Task 3: Cabin members, matching `emo_cabin_members`
- [ ] Add a header with the "N / limit enrolled" count only if the limit is already in state, otherwise "N enrolled". Add a privacy note card. Member cards get an avatar or initial, a relationship pill and the real photo count, with actions in a row. Add an extended FAB "Add cabin member".
- [ ] Build, take a screenshot, and repeat the Amit → Ankur check. Commit.

### Task 4: Plans, matching `emo_plans`
- [ ] Use the existing monthly/yearly state if there is one. Plan cards show the price in headline size, a CURRENT PLAN pill and benefit rows. Keep the existing buttons and their actions.
- [ ] Build, take a screenshot, and commit.

### Task 5: What EMO remembers, matching `emo_what_emo_remembers`
- [ ] Add "Forget all" in the top bar actions, a SHARED HISTORY milestone list and a SAVED PLACES card with Forget buttons. Use the existing data only.
- [ ] Build, take a screenshot with Hindi place names, and commit.

### Task 6: Usage & cost, matching `emo_usage_cost`
- [ ] Use a segmented period selector, a hero total card, a 2×2 metric grid and the existing chart and breakdown restyled into cards. Numbers use the mono font.
- [ ] Build, take a screenshot, and commit.

### Task 7: Sign-in, matching `emo_google_sign_in`
- [ ] Add the EMO wordmark with a CO-PILOT pill, the tagline and a one-line description that only mentions features the app has. Use a full-width "Continue with Google" button and a privacy footnote. The sign-in behaviour stays the same.
- [ ] Build, take a screenshot if reachable without signing out (otherwise use a compose preview), and commit.

### Task 8: Home header and mic dock, matching `emo_companion_home`
- [ ] Header pills: drive mode · language from existing state, and the recognised person only when state has one. Keep the settings icon button. Add a full-width mic button "Say "Hey EMO" or tap to talk" that calls the existing tap-to-talk handler. The face stays as it is. No drive strip, no sleepiness watch, and no quick chips unless an existing command API takes a text line.
- [ ] Build, take a screenshot, run one Live conversation and check the EngineRouter log. Commit.
