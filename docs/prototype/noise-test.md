# Gemini Live noise test: procedure

The judges asked us to *prove* sub-second Hinglish barge-in under highway and cabin noise. This is
how the numbers are produced. Everything is measured by the app itself (`LiveMetricsRecorder`)
and summarised by `scripts/live_report.py`.

## What is measured

| Number | Definition | Where |
| --- | --- | --- |
| Reply latency | Driver's speech end (local voice detection on the echo-cancelled mic) → EMO's first audio written to the speaker | `live_turns.csv` `latency_ms` |
| Transcript latency | Last fragment of the driver's transcript → EMO's first audio. A second estimate that doesn't depend on our voice detector | `transcript_latency_ms` |
| Talk-over → silence | Driver starts speaking over EMO (3 voiced frames, 120 ms) → playback stopped on the server's `interrupted` | `interrupt_to_silence_ms` |
| False interruption | EMO cut off, but nothing was transcribed within 2.5 s: noise or echo, not the driver | `false_interruption` |
| Tool success | Tool calls answered vs failed/timed out/cancelled | `tool_calls`, `tool_failures`, `tool_cancellations` |

Pass bar: **p50 reply latency < 1000 ms, p90 < 1500 ms, talk-over → silence p50 < 500 ms,
false interruptions ≤ 1 per 40 phrases**, in every noise condition.

## Setup

1. Debug build installed (`./gradlew :app:assembleDebug && adb install -r app/build/outputs/apk/debug/app-debug.apk`).
   The timing readout (top-left) shows `LIVE gemini-3.8-live · <route> · AEC|gated`. If it isn't
   there, the session fell back to the text engine: check `adb logcat -s EngineRouter GeminiClient`.
2. Clear old results: `adb shell rm -rf /sdcard/Android/data/com.amit.emopal/files/metrics`.
3. Phone in its dashboard mount, paired to the car (route should read `bt-hfp`). Run one round on
   the phone speaker too (`speaker`), since that's the fallback demo setup.

## Conditions

Play recorded noise through the car speakers at real-drive level (measure once with a phone SPL
app at the driver's head, note the dB):

| ID | Condition |
| --- | --- |
| N0 | Parked, engine off, quiet (baseline) |
| N1 | Highway 80 km/h, windows up, AC low |
| N2 | Highway 80 km/h, windows up, AC high |
| N3 | Highway 80 km/h, driver window half down |
| N4 | City traffic with horns, windows up |
| N5 | N1 + music playing at low volume |

## Run

For each condition, start a session ("Hey Sarthi") and read the 40 phrases in
[`hinglish-40.md`](hinglish-40.md) in order, one per EMO reply. Phrases marked **[cut]** are
barge-in phrases: say them *while EMO is still talking* about the previous one.

Between conditions, end the session (say "bye" or wait for it to time out) so each condition is its
own session row. Write the condition ID and the measured dB in the notes column of the sheet.

## Collect and report

```bash
adb pull /sdcard/Android/data/com.amit.emopal/files/metrics ./live-metrics
python3 scripts/live_report.py ./live-metrics --conditions N0,N1,N2,N3,N4,N5
```

The script maps sessions to conditions in time order (first session = first condition), prints the
results table for the proof slide, and writes `live-metrics/report.md`. Score phrase accuracy by
hand from the `user_text` / `emo_text` columns (debug builds log both transcripts) against the
expected action in the sheet.
