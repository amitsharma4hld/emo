#!/usr/bin/env bash
# Deploys server/vertex-proxy to Cloud Run and writes VERTEX_PROXY_KEY / VERTEX_PROXY_URL into
# local.properties.
#
#   bash server/vertex-proxy/deploy.sh             # rotates the app key (rebuild the app after)
#   KEEP_KEY=1 bash server/vertex-proxy/deploy.sh  # keeps the key already in local.properties
#
# Also creates (idempotently) the BigQuery table the fleet telemetry lands in, and lets the
# proxy's service account write to it.
set -euo pipefail
cd "$(dirname "$0")"
PROPS=../../local.properties
PROJECT=emopal-dc39f
REGION=asia-south1
LIVE_LOCATION=asia-south1
SA="emo-vertex-ai@$PROJECT.iam.gserviceaccount.com"
BQ_DATASET=emopal_fleet
BQ_TABLE=sessions

if [[ "${KEEP_KEY:-}" == "1" ]]; then
  KEY=$(grep -E '^VERTEX_PROXY_KEY=' "$PROPS" | head -1 | cut -d= -f2-)
  [[ ${#KEY} -ge 32 ]] || { echo "KEEP_KEY=1 but no VERTEX_PROXY_KEY in local.properties" >&2; exit 1; }
else
  KEY=$(openssl rand -hex 32)
fi

# Fleet telemetry table. Columns match TELEMETRY_FIELDS in server.js.
if ! bq --project_id "$PROJECT" show "$PROJECT:$BQ_DATASET" >/dev/null 2>&1; then
  bq --project_id "$PROJECT" mk --location "$REGION" --dataset "$PROJECT:$BQ_DATASET"
fi
if ! bq --project_id "$PROJECT" show "$PROJECT:$BQ_DATASET.$BQ_TABLE" >/dev/null 2>&1; then
  bq --project_id "$PROJECT" mk --table --time_partitioning_field received_at \
    "$PROJECT:$BQ_DATASET.$BQ_TABLE" \
    session_id:STRING,install_id:STRING,engine:STRING,model:STRING,route:STRING,started_at:TIMESTAMP,received_at:TIMESTAMP,duration_s:FLOAT,drive_minutes:FLOAT,turns:INTEGER,input_audio_s:FLOAT,output_audio_s:FLOAT,prompt_tokens:INTEGER,response_tokens:INTEGER,total_tokens:INTEGER,input_audio_tokens:INTEGER,output_audio_tokens:INTEGER,input_text_tokens:INTEGER,output_text_tokens:INTEGER,tool_calls:INTEGER,tool_failures:INTEGER,tool_cancellations:INTEGER,interruptions:INTEGER,false_interruptions:INTEGER,latency_p50_ms:FLOAT,latency_p90_ms:FLOAT,interrupt_p50_ms:FLOAT,reconnects:INTEGER,est_cost_usd:FLOAT,app_version:STRING,plan:STRING,lite_turns:INTEGER,live_turns:INTEGER,reader_turns:INTEGER,shortcut_turns:INTEGER,capped_turns:INTEGER,cached_tokens:INTEGER,cost_inr:FLOAT,user_id:STRING
fi
gcloud projects add-iam-policy-binding "$PROJECT" \
  --member "serviceAccount:$SA" --role roles/bigquery.dataEditor --condition=None --quiet >/dev/null

# Env vars use gcloud's alternate delimiter (^@^) so PLAN_LIMITS_JSON may contain commas.
ENV_VARS="GOOGLE_CLOUD_PROJECT=$PROJECT@VERTEX_LOCATION=global@VERTEX_LIVE_LOCATION=$LIVE_LOCATION@EMO_APP_KEY=$KEY@BQ_DATASET=$BQ_DATASET@BQ_TABLE=$BQ_TABLE"
[[ -n "${PLAN_LIMITS_JSON:-}" ]] && ENV_VARS="$ENV_VARS@PLAN_LIMITS_JSON=$PLAN_LIMITS_JSON"
# Sign-in and backend wiring: passed only when set in the caller's shell (values are never echoed).
# FIREBASE_PROJECT_ID is required by the server; without BACKEND_URL + INTERNAL_SECRET the denylist
# is disabled (bans and the spend ceiling are not enforced).
for V in FIREBASE_PROJECT_ID BACKEND_URL INTERNAL_SECRET; do
  [[ -n "${!V:-}" ]] && ENV_VARS="$ENV_VARS@$V=${!V}"
done
[[ -n "${FIREBASE_PROJECT_ID:-}" ]] || echo "WARNING: FIREBASE_PROJECT_ID is not set; the new proxy refuses to start without it (use $PROJECT)." >&2

# --timeout 3600: a Live WebSocket is one long request; Cloud Run's default 5 min would cut it.
# --session-affinity keeps a reconnecting client on the same instance where possible.
gcloud run deploy emo-vertex-proxy \
  --source . \
  --project "$PROJECT" \
  --region "$REGION" \
  --service-account "$SA" \
  --allow-unauthenticated \
  --memory 256Mi \
  --timeout 3600 \
  --session-affinity \
  --set-env-vars "^@^$ENV_VARS" \
  --quiet

URL=$(gcloud run services describe emo-vertex-proxy --project "$PROJECT" --region "$REGION" --format='value(status.url)')

# Replace any previous values, then append the new ones.
grep -vE '^(VERTEX_PROXY_KEY|VERTEX_PROXY_URL)=' "$PROPS" > "$PROPS.tmp" && mv "$PROPS.tmp" "$PROPS"
printf 'VERTEX_PROXY_URL=%s\nVERTEX_PROXY_KEY=%s\n' "$URL" "$KEY" >> "$PROPS"
# Existing tables need the per-plan telemetry columns added once (the mk above only covers new tables).
echo "If emopal_fleet.sessions already existed, add the new columns once:"
echo "  bq --project_id $PROJECT query --use_legacy_sql=false 'ALTER TABLE \`$PROJECT.$BQ_DATASET.$BQ_TABLE\` ADD COLUMN IF NOT EXISTS plan STRING, ADD COLUMN IF NOT EXISTS lite_turns INT64, ADD COLUMN IF NOT EXISTS live_turns INT64, ADD COLUMN IF NOT EXISTS reader_turns INT64, ADD COLUMN IF NOT EXISTS shortcut_turns INT64, ADD COLUMN IF NOT EXISTS capped_turns INT64, ADD COLUMN IF NOT EXISTS cached_tokens INT64, ADD COLUMN IF NOT EXISTS cost_inr FLOAT64'"
echo "Per-user telemetry needs the user_id column (existing table, once):"
echo "  bq --project_id $PROJECT query --use_legacy_sql=false 'ALTER TABLE \`$PROJECT.$BQ_DATASET.$BQ_TABLE\` ADD COLUMN IF NOT EXISTS user_id STRING'"
echo "Deployed: $URL (key and URL written to local.properties)"
