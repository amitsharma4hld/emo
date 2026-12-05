-- Fleet unit economics from real sessions (BigQuery: emopal-dc39f.emopal_fleet.sessions).
-- Save as a view and point a Looker Studio report at it for the shareable cost page.
--
-- est_cost_usd is computed on the phone from the server's own usageMetadata token counts
-- × LivePrices (LiveCostModel.kt). Check those prices against the Vertex AI pricing page.
-- Assumes a 10 h shift with 20 min of talk; change the two constants to a fleet's real numbers.

DECLARE shift_hours FLOAT64 DEFAULT 10;
DECLARE talk_minutes_per_shift FLOAT64 DEFAULT 20;
DECLARE usd_inr FLOAT64 DEFAULT 84;

WITH s AS (
  SELECT
    DATE(received_at, 'Asia/Kolkata') AS day,
    install_id,
    model,
    duration_s / 60 AS session_min,
    input_audio_s / 60 AS mic_min,
    output_audio_s / 60 AS emo_min,
    est_cost_usd,
    latency_p50_ms,
    latency_p90_ms,
    interrupt_p50_ms,
    false_interruptions,
    turns,
    prompt_tokens,
    response_tokens
  FROM `emopal-dc39f.emopal_fleet.sessions`
  WHERE engine = 'gemini-live'
)
SELECT
  day,
  model,
  COUNT(*) AS sessions,
  COUNT(DISTINCT install_id) AS drivers,
  ROUND(SUM(session_min), 1) AS session_minutes,
  ROUND(SUM(emo_min), 1) AS emo_talk_minutes,
  ROUND(SUM(est_cost_usd), 4) AS cost_usd,
  ROUND(SAFE_DIVIDE(SUM(est_cost_usd), SUM(session_min)), 5) AS usd_per_session_minute,
  ROUND(SAFE_DIVIDE(SUM(est_cost_usd), SUM(session_min)) * talk_minutes_per_shift, 3) AS usd_per_shift,
  ROUND(SAFE_DIVIDE(SUM(est_cost_usd), SUM(session_min)) * talk_minutes_per_shift * usd_inr, 1) AS inr_per_shift,
  ROUND(SAFE_DIVIDE(SUM(est_cost_usd), SUM(session_min)) * talk_minutes_per_shift / shift_hours, 4) AS usd_per_driver_hour,
  ROUND(SAFE_DIVIDE(SUM(prompt_tokens), SUM(turns))) AS avg_context_tokens_per_turn,
  APPROX_QUANTILES(latency_p50_ms, 2)[OFFSET(1)] AS median_session_latency_p50_ms,
  MAX(latency_p90_ms) AS worst_session_latency_p90_ms,
  APPROX_QUANTILES(interrupt_p50_ms, 2)[OFFSET(1)] AS median_interrupt_ms,
  SUM(false_interruptions) AS false_interruptions
FROM s
GROUP BY day, model
ORDER BY day DESC, model;
