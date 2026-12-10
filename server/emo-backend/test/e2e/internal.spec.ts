import type { NestFastifyApplication } from '@nestjs/platform-fastify';
import { Pool } from 'pg';
import { createApp } from '../../src/app.factory';
import { BIGQUERY, CLOCK, FIREBASE_ADMIN, FIREBASE_VERIFIER } from '../../src/common/tokens';
import { runMigrations } from '../../src/database/migrate';
import { FakeUsageWarehouse } from '../fakes/bigquery';
import { FakeFirebaseAdmin, FakeFirebaseVerifier } from '../fakes/firebase';

describe('GET /internal/denylist', () => {
  let app: NestFastifyApplication;
  let pool: Pool;
  const nowMs = Date.parse('2026-12-10T12:00:00Z');
  const clock = { now: () => new Date(nowMs) };
  const SECRET = process.env.INTERNAL_SECRET!;
  const get = (headers: Record<string, string> = { authorization: `Bearer ${SECRET}` }) => app.inject({ method: 'GET', url: '/internal/denylist', headers });
  const user = (id: string, banned = false) => pool.query('INSERT INTO emo.users (id, banned_at) VALUES ($1, $2)', [id, banned ? new Date(nowMs) : null]);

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
    await pool.query('TRUNCATE emo.usage_rollups');
  });

  it('rejects a missing, wrong, different-length or non-Bearer secret with 401 INVALID_INTERNAL_SECRET', async () => {
    const cases: Array<Record<string, string>> = [
      {},
      { authorization: 'Bearer nope' },
      { authorization: `Bearer ${SECRET}-and-more` },
      { authorization: SECRET }, // no Bearer scheme
      { authorization: 'Bearer ' },
      { 'x-internal-secret': SECRET }, // the old header is no longer read: it would land in Caddy's access log
    ];
    for (const headers of cases) {
      const res = await get(headers);
      expect(res.statusCode).toBe(401);
      expect(res.json().code).toBe('INVALID_INTERNAL_SECRET');
    }
  });

  it('lists banned users, non-FREE plans (grant or Play), current-month spend above zero, and the limits', async () => {
    await user('banned1', true);
    await user('free1');
    await user('granted');
    await user('subbed');
    await user('expired');
    await pool.query("INSERT INTO emo.plan_grants (user_id, plan, starts_at, expires_at) VALUES ('granted','PRO',$1,$2), ('expired','MAX',$3,$4)", [new Date(nowMs - 86400000), new Date(nowMs + 86400000), new Date(nowMs - 9 * 86400000), new Date(nowMs - 86400000)]);
    await pool.query("INSERT INTO emo.subscriptions (user_id, product_id, purchase_token, state, expires_at) VALUES ('subbed','emo_plus','t1','ACTIVE',$1)", [new Date(nowMs + 86400000)]);
    await pool.query(
      "INSERT INTO emo.usage_rollups (user_id, month, turns, live_turns, cost_inr) VALUES ('free1','2026-12',3,0,41.5), ('granted','2026-12',3,0,0), ('granted','2026-11',3,0,99), ('subbed','2026-12',1,0,7)",
    );
    const res = await get();
    expect(res.statusCode).toBe(200);
    const body = res.json();
    expect(body.generatedAt).toBe(new Date(nowMs).toISOString());
    expect(body.banned).toEqual(['banned1']);
    expect(body.plans).toEqual({ granted: 'PRO', subbed: 'PLUS' });
    expect(body.spendInr).toEqual({ free1: 41.5, subbed: 7 });
    expect(Object.keys(body.limits).sort()).toEqual(['FREE', 'MAX', 'PLUS', 'PRO']);
    expect(body.limits.PRO.dailyTurns).toBe(150);
  });

  it('uses the Asia/Kolkata month: 2026-12-31 20:00Z is already January', async () => {
    const lateApp = await createApp({ [FIREBASE_VERIFIER]: new FakeFirebaseVerifier(), [FIREBASE_ADMIN]: new FakeFirebaseAdmin(), [BIGQUERY]: new FakeUsageWarehouse(), [CLOCK]: { now: () => new Date('2026-12-31T20:00:00Z') } });
    await lateApp.init();
    await lateApp.getHttpAdapter().getInstance().ready();
    await user('u1');
    await pool.query("INSERT INTO emo.usage_rollups (user_id, month, cost_inr) VALUES ('u1','2026-12',5), ('u1','2027-01',2)");
    const res = await lateApp.inject({ method: 'GET', url: '/internal/denylist', headers: { authorization: `Bearer ${SECRET}` } });
    expect(res.json().spendInr).toEqual({ u1: 2 });
    await lateApp.close();
  });
});
