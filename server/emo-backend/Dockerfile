# --- build ---
FROM node:22-bookworm-slim AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci
COPY tsconfig.json tsconfig.build.json ./
COPY src ./src
RUN npm run build && npm prune --omit=dev

# --- runtime: small image, non-root user, no dev dependencies or source ---
FROM node:22-bookworm-slim
ENV NODE_ENV=production
WORKDIR /app
# pg_dump (daily backup job) must be at least the server's major version: Supabase runs Postgres 17,
# which Debian bookworm does not ship, so it comes from the PGDG repository.
RUN apt-get update \
 && apt-get install -y --no-install-recommends tini wget ca-certificates curl gnupg \
 && install -d /usr/share/keyrings \
 && curl -fsSL https://www.postgresql.org/media/keys/ACCC4CF8.asc | gpg --dearmor -o /usr/share/keyrings/pgdg.gpg \
 && echo "deb [signed-by=/usr/share/keyrings/pgdg.gpg] https://apt.postgresql.org/pub/repos/apt bookworm-pgdg main" > /etc/apt/sources.list.d/pgdg.list \
 && apt-get update \
 && apt-get install -y --no-install-recommends postgresql-client-17 \
 && apt-get purge -y --auto-remove curl gnupg \
 && rm -rf /var/lib/apt/lists/*
COPY --from=build /app/node_modules ./node_modules
COPY --from=build /app/dist ./dist
COPY drizzle ./drizzle
COPY deploy/env ./deploy/env
COPY package.json ./
ARG APP_VERSION=dev
ENV APP_VERSION=$APP_VERSION
RUN mkdir -p /backups && chown node:node /backups
USER node
EXPOSE 3000
HEALTHCHECK --interval=30s --timeout=3s CMD wget -qO- http://127.0.0.1:3000/health || exit 1
ENTRYPOINT ["/usr/bin/tini", "--"]
# Loads deploy/env/<APP_ENV>.env for non-secret settings; real env vars (secrets from the
# hosting platform) take precedence over the file (node --env-file never overrides existing vars).
CMD ["sh", "-c", "exec node --enable-source-maps --env-file=deploy/env/${APP_ENV:?APP_ENV must be set to dev or prod}.env dist/main.js"]
