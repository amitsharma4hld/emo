import type { NestFastifyApplication } from '@nestjs/platform-fastify';
import { Pool } from 'pg';
import { createApp } from '../../src/app.factory';
import { BIGQUERY, CLOCK, FIREBASE_ADMIN, FIREBASE_VERIFIER } from '../../src/common/tokens';
import { runMigrations } from '../../src/database/migrate';
import { FakeUsageWarehouse } from '../fakes/bigquery';
import { FakeFirebaseAdmin, FakeFirebaseVerifier } from '../fakes/firebase';

const UNLIMITED = 2147483647;
const SEED = {
  FREE: { dailyTurns: 10, liveTurnsPerDay: 0, monthlyBudgetInr: 50, webAnswersPerDay: 0, cabinMembers: 1, savedPlaces: 2, fullMemory: false, priority: false, allTools: false },
  PLUS: { dailyTurns: 40, liveTurnsPerDay: 2, monthlyBudgetInr: 110, webAnswersPerDay: 5, cabinMembers: 4, savedPlaces: UNLIMITED, fullMemory: true, priority: false, allTools: true },
  PRO: { dailyTurns: 150, liveTurnsPerDay: 8, monthlyBudgetInr: 360, webAnswersPerDay: 30, cabinMembers: 8, savedPlaces: UNLIMITED, fullMemory: true, priority: true, allTools: true },
  MAX: { dailyTurns: 400, liveTurnsPerDay: 400, monthlyBudgetInr: 1400, webAnswersPerDay: 100, cabinMembers: UNLIMITED, savedPlaces: UNLIMITED, fullMemory: true, priority: true, allTools: true },
};

describe('plans', () => {
  let app: NestFastifyApplication;
  let pool: Pool;
  let nowMs = Date.parse('2026-12-10T12:00:00Z');
  const clock = { now: () => new Date(nowMs) };
  const me = (uid: string) => app.inject({ method: 'POST', url: '/v1/me', headers: { authorization: `Bearer tok-${uid}` } });

  beforeAll(async () => {
    pool = new Pool({ connectionString: process.env.DATABASE_URL });
    await pool.query('DROP SCHEMA IF EXISTS emo CASCADE');
    await pool.query('DROP SCHEMA IF EXISTS drizzle CASCADE');
    await runMigrations(process.env.DATABASE_URL!);
    app = await createApp({ [FIREBASE_VERIFIER]: new FakeFirebaseVerifier(), [FIREBASE_ADMIN]: new FakeFirebaseAdmin(), [BIGQUERY]: new FakeUsageWarehouse(), [CLOCK]: clock });
    await app.init();
    await app.getHttpAdapter().getInstance().ready();
  });
  afterAll(async () => {
    await app.close();
    await pool.end();
  });
  beforeEach(async () => {
    await pool.query('TRUNCATE emo.users CASCADE');
  });

  it('serves the seeded limits publicly, unlimited as Int.MAX_VALUE', async () => {
    const res = await app.inject({ method: 'GET', url: '/v1/plan-limits' });
    expect(res.statusCode).toBe(200);
    expect(res.json()).toEqual(SEED);
  });

  it('returns a PRO grant as plan PRO from the grant with the PRO limits', async () => {
    await me('g1');
    const expires = new Date(nowMs + 3 * 86400000);
    await pool.query("INSERT INTO emo.plan_grants (user_id, plan, starts_at, expires_at, reason, granted_by) VALUES ('g1','PRO',$1,$2,'test','admin')", [new Date(nowMs - 86400000), expires]);
    const body = (await me('g1')).json();
    expect(body).toMatchObject({ plan: 'PRO', planSource: 'grant', planExpiresAt: expires.toISOString() });
    expect(body.limits.dailyTurns).toBe(150);
    expect(body.limits).toEqual(SEED.PRO);
  });

  it('uses a Play subscription and falls to FREE after it lapses', async () => {
    await me('s1');
    const expires = new Date(nowMs + 86400000);
    await pool.query(
      "INSERT INTO emo.subscriptions (user_id, product_id, base_plan_id, purchase_token, state, expires_at, auto_renewing) VALUES ('s1','emo_plus','monthly','pt-1','CANCELED',$1,false)",
      [expires],
    );
    expect(await me('s1').then((r) => r.json())).toMatchObject({ plan: 'PLUS', planSource: 'play', planExpiresAt: expires.toISOString() });
    nowMs += 2 * 86400000;
    expect(await me('s1').then((r) => r.json())).toMatchObject({ plan: 'FREE', planSource: 'free', planExpiresAt: null });
    nowMs -= 2 * 86400000;
  });
});
