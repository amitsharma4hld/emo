#!/usr/bin/env bash
# One-time network setup for EMO next to Purely. Creates the emo_edge network and renders emo.caddy.
# It PRINTS the Purely edits; it never changes anything under /opt/purely itself.
#   ./setup-network.sh [dev-hostname]
set -euo pipefail
cd "$(dirname "$0")"

HOST="${1:-emo-api-dev.130-210-50-176.sslip.io}"

docker network inspect emo_edge >/dev/null 2>&1 || docker network create emo_edge
sed "s|__EMO_DEV_HOST__|${HOST}|g" emo.caddy.template > emo.caddy
echo "Rendered emo.caddy for ${HOST}"

cat <<MSG

Next, by hand (Purely is not touched until step 4):

1. Edit /opt/purely/compose.yml:
     services:
       caddy:
         networks: [internal, emo_edge]
     networks:
       emo_edge:
         external: true
         name: emo_edge

2. Copy the site block:
     cp $(pwd)/emo.caddy /opt/purely/sites/emo.caddy

3. Validate Purely's Caddyfile with the new site before touching the running Caddy. If this fails,
   remove /opt/purely/sites/emo.caddy and stop here.
     docker compose -f /opt/purely/compose.yml run --rm --no-deps caddy caddy validate --config /etc/caddy/Caddyfile

4. Recreate ONLY Purely's Caddy. This is a 5-10 s Purely blip: run it late at night.
     docker compose -f /opt/purely/compose.yml up -d --no-deps caddy
MSG
