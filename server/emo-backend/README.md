# emo-backend

NestJS 11 + Fastify + Drizzle service for EMO accounts. Data lives in Postgres schema `emo` (Supabase, session-mode pooler on port 5432; never 6543).

    npm ci
    docker compose -f docker-compose.test.yml up -d   # test Postgres on :5434
    npm test
    npm run lint:types
    npm run db:migrate                                # needs DATABASE_URL(_UNPOOLED)

Configuration is validated at startup (`src/config/env.ts`); see `.env.example`.
