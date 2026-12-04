#!/usr/bin/env bash
# Deploys server/vertex-proxy to Cloud Run and writes VERTEX_PROXY_KEY / VERTEX_PROXY_URL into
# local.properties. Re-running rotates the app key (old APKs stop working until rebuilt).
set -euo pipefail
cd "$(dirname "$0")"
PROPS=../../local.properties
PROJECT=emopal-dc39f
REGION=asia-south1

KEY=$(openssl rand -hex 32)
gcloud run deploy emo-vertex-proxy \
  --source . \
  --project "$PROJECT" \
  --region "$REGION" \
  --service-account "emo-vertex-ai@$PROJECT.iam.gserviceaccount.com" \
  --allow-unauthenticated \
  --memory 256Mi \
  --set-env-vars "GOOGLE_CLOUD_PROJECT=$PROJECT,VERTEX_LOCATION=global,EMO_APP_KEY=$KEY" \
  --quiet

URL=$(gcloud run services describe emo-vertex-proxy --project "$PROJECT" --region "$REGION" --format='value(status.url)')

# Replace any previous values, then append the new ones.
grep -vE '^(VERTEX_PROXY_KEY|VERTEX_PROXY_URL)=' "$PROPS" > "$PROPS.tmp" && mv "$PROPS.tmp" "$PROPS"
printf 'VERTEX_PROXY_URL=%s\nVERTEX_PROXY_KEY=%s\n' "$URL" "$KEY" >> "$PROPS"
echo "Deployed: $URL (key and URL written to local.properties)"
