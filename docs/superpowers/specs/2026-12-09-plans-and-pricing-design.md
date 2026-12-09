# EMO on the Play Store: plans and pricing

Date: 2026-12-09. Scope: prices and what each plan includes. Building it (routing, billing,
usage tracking) is a separate design.

## Why

EMO is leaving the hackathon and going to the Play Store on a subscription. A driver has to be
able to use it all month while every plan stays profitable for us. One ladder serves both
private car owners (about 15 turns a day) and commercial drivers (80–200 turns a shift).

## Decided

- Every plan mixes **Gemini Live** and **3.5-flash-lite (thinking off, prompt cached)**. EMO picks
  per turn: commands go to flash-lite, conversation goes to Live. The user never sees the split,
  and the Live share is tuned after launch from real usage.
- Flash-lite turns speak in **the same voice as Live ("Puck")**, so a switch can't be heard.
  *Amended 2026-12-09:* measured, Gemini TTS took 2.6–6 s a line, too slow. Instead, a second,
  minimal Live session reads the reply word for word: first audio in 0.33–0.47 s, about ₹0.10 a
  line, the same voice. A short **filler line** ("ठीक है", "देखता हूँ…"), saved as audio on the phone, plays
  straight away and covers flash-lite's extra second.
- **Safety works on every plan, Free included**: the sleepiness watch (on-device camera) and the
  voice shortcuts for it ("नींद आ रही है", "chup ho jao", speed). These run on the phone, not through
  the model, because flash-lite missed `watchMe` 4 times in the replay.
- No monthly allowance that can run out partway through the month. Limits are **daily** fair use.
- At least 4 plans. The top plan shows every feature EMO supports, at ₹3,999 or less. Live and
  flash-lite are never mentioned to users, so the mix behind any plan can change at any time.

## Approaches considered

- A. Plans differ only by monthly AI allowance. Rejected: users would run out partway through the month.
- C. Separate Personal and Driver lines. Rejected: drivers would buy the Personal plan.
- **B, chosen and changed:** plans differ by experience and daily fair use, and every plan mixes
  Live and flash-lite behind one voice.

## Cost basis (measured 2026-12-09, 232 real driver lines replayed; ₹92/$)

| Per turn | Today | After optimisations* |
|---|---|---|
| Flash-lite + Gemini TTS voice | ₹0.17 | ₹0.12 |
| Gemini Live | ₹0.95 | ₹0.60 |

*Optimisations: prompt cache hits ≥95% (76% today); Live prompt and tool list trimmed; Live
uses built-in Google Search instead of the `webSearch` function; saved audio for common replies.
On Live, thinking can't be switched off (not allowlisted, and it isn't billed) and caching isn't
offered.

What we keep of each rupee: Play's 15% and GST 18% (included in the price) leave **72%**.

## The plans (what the user sees)

Live and flash-lite never appear on the store page or in the app. Plans are sold on features and
daily use. "Max" is sold as *everything EMO can do*, not as "more Live".

| | **Free** | **Plus** | **Pro** | **Max** |
|---|---|---|---|---|
| Price / month | ₹0 | **₹299** | **₹999** | **₹3,999** |
| Price / year | — | ₹2,499 (30% off) | ₹7,999 (33% off) | ₹31,999 (33% off) |
| For | trying EMO | private car, daily commute | commercial / long-shift drivers | everything EMO supports |
| Conversations with EMO / day (fair use) | 10 | 40 | 150 | 400 |
| Sleepiness watch + safety shortcuts | ✓ | ✓ | ✓ | ✓ |
| On-device commands after the daily cap (play/pause, navigate home/work) | ✓ | ✓ | ✓ | ✓ |
| Music, navigation, photos | basic | ✓ | ✓ | ✓ |
| Nearby places, trip estimates | — | ✓ | ✓ | ✓ |
| Web answers (Google search) | — | 5/day | 30/day | unlimited (fair use) |
| Calls, messages, reminders, alarms, calendar | — | ✓ | ✓ | ✓ |
| Games, photo/clip capture, drive personas | — | ✓ | ✓ | ✓ |
| Memory (preferences, saved places) | name + 2 places | full | full | full |
| Cabin members recognised | driver only | 4 | 8 | unlimited |
| Shift report (sleepiness alerts, drive time, stops) | — | — | ✓ | ✓ |
| Priority when Gemini is busy | — | — | ✓ | ✓ |
| Early access to new features | — | — | — | ✓ |

## Behind the scenes (never shown)

| | Free | Plus | Pro | Max |
|---|---|---|---|---|
| Live for conversation, starting point | none | ~2 turns/day | ~8 turns/day | as much as the budget allows |
| Monthly AI budget per user (router target) | ₹50 | ₹110 | ₹360 | ₹1,400 |

The router changes the Live share on the fly to keep each user inside their plan's budget. That
includes Max: if someone buys it and talks all day, more of their turns quietly go to flash-lite.

### How the economics work out (AI cost as a share of what we keep)

| User | Plan | Today | Optimised |
|---|---|---|---|
| Commuter, 15 turns/day | Plus ₹299 (keep ₹215) | ₹123 (57%) | ₹83 (39%) |
| Driver, 80 turns/shift ×26 | Pro ₹999 (keep ₹720) | ₹516 (72%) | ₹349 (48%) |
| Heavy driver, 150/shift (cap) | Pro | ₹825 (115%) | ₹567 (79%) |
| Max at budget (₹1,400) | Max ₹3,999 (keep ₹2,881) | ₹1,400 (49%) | ₹1,400 (49%) |
| Max ceiling, 400/day ×30, all flash-lite | Max | ₹2,040 (71%) | ₹1,440 (50%) |
| Free user at cap every day | Free | ₹51 | ₹36 |

- The **monthly AI budget per user** is how the routing stays safe. When a user is on track to go
  over budget, the router quietly sends more of their conversation to flash-lite. With the same
  voice, they won't notice. That covers the heavy-driver row, which loses money at today's costs.
- At today's costs, the margins only hold with that budget in place. The optimisations above are
  what make the plans healthy. They should land before launch.
- The **median user** sets the anchor prices: the commuter median (15 turns) → Plus, and the
  commercial median (80 turns, ₹7.5–13.6 a shift) → Pro.
- Max's worst case is a user at the 400-a-day cap every day, with the router pushed fully to
  flash-lite. That still costs less than what we keep (₹2,040 of ₹2,881 at today's costs).
  Steps up the ladder: ₹299 → ₹999 → ₹3,999 (about 3–4× each).

## How the prices compare

ChatGPT Go / Gemini AI Plus ₹399, ChatGPT Plus ₹1,999, Gemini AI Pro ₹1,950, Alexa+ ₹2,000
(free with Prime), ChatGPT Pro ~₹10.7k+. Companion apps $5–20. Fleet AI dashcams
₹1,500–4,000 per vehicle per month plus ₹12–25k of hardware. Plus sits below the ₹399 AI price
point. Pro costs less than a fleet dashcam subscription and needs no hardware. Max (₹3,999) sits
between Alexa+/Gemini AI Pro (~₹2,000) and ChatGPT Pro (~₹10.7k+).

## Not in scope

- Building: the per-turn router, filler audio, on-device shortcuts, Play Billing, per-user budget tracking.
- Fleet or B2B accounts, family sharing, a free trial of paid plans (all possible later).

## Left to the builder

- Exact filler phrases and when they play.
- How "conversation vs command" is classified (tool-like intent → flash-lite).
- Where fair-use limits reset (local midnight vs 24h rolling).
