# Stitch restyle before the finale — short design (2026-12-17)

**Why:** The Build with Google Gemini finale is on 2026-12-18 at 11:20 IST. The jury should see a finished product. The Gemini Live demo already works and must not break.

**Source:** Google Stitch export (9 HTML screens): home, Focus-drive home, sign-in, language setup, settings, cabin members, what EMO remembers, plans, usage & cost.

**Goals**
- Theme matches Stitch: dark navy surfaces, mint `#6EE7CC` accent, Stitch corner radii, Wix Madefor Display headings and Instrument Sans body text.
- Settings, Cabin members, Plans, Memory, Usage and Sign-in match their Stitch layouts and show real data.
- Home gets header pills (mode · language, recognised person) and a mic button. The face stays as it is. Quick-prompt chips are added only if each one sends a real command.

**Non-goals:** no drive-context strip, no sleepiness-watch control, no new behaviour, no navigation rewrite.

**Anti-goals:** breaking the Live session path, the wake word or the fixes in e29f264. Showing sample data (fake counts or prices) as if it were real.

**Approaches considered**
1. Theme only. Safest, but screens keep their current layouts. Not enough polish.
2. Theme plus a per-screen restyle using real data and no new behaviour. **Chosen.** Good polish, and each screen is its own commit so any one can be reverted.
3. Full Stitch home including new features. Means new behaviour the night before the finale. Rejected.

**Left to the builder:** component details, how the fonts are loaded (downloadable or bundled), icon choices.

**Verification:** every screen is checked on the phone (SM-F776B) with a screenshot, and one Live conversation is run after the home change.
