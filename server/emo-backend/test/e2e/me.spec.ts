import type { NestFastifyApplication } from '@nestjs/platform-fastify';
import { Pool } from 'pg';
import { createApp } from '../../src/app.factory';
import { BIGQUERY, FIREBASE_ADMIN, FIREBASE_VERIFIER } from '../../src/common/tokens';
import { runMigrations } from '../../src/database/migrate';
import { FakeUsageWarehouse } from '../fakes/bigquery';
import { FakeFirebaseAdmin, FakeFirebaseVerifier } from '../fakes/firebase';

describe('/v1/me', () => {
  let app: NestFastifyApplication;
  let pool: Pool;
  const warehouse = new FakeUsageWarehouse();
  const admin = new FakeFirebaseAdmin();

  const call = (method: 'POST' | 'PATCH' | 'PUT' | 'DELETE', url: string, uid: string | null, payload?: object) =>
    app.inject({ method, url, headers: uid ? { authorization: `Bearer tok-${uid}` } : {}, ...(payload ? { payload } : {}) });
  const signUp = (uid: string) => call('POST', '/v1/me', uid);

  beforeAll(async () => {
    pool = new Pool({ connectionString: process.env.DATABASE_URL });
    await pool.query('DROP SCHEMA IF EXISTS emo CASCADE');
    await pool.query('DROP SCHEMA IF EXISTS drizzle CASCADE');
    await runMigrations(process.env.DATABASE_URL!);
    app = await createApp({ [FIREBASE_VERIFIER]: new FakeFirebaseVerifier(), [FIREBASE_ADMIN]: admin, [BIGQUERY]: warehouse });
    await app.init();
    await app.getHttpAdapter().getInstance().ready();
  });

  afterAll(async () => {
    await app.close();
    await pool.end();
  });

  beforeEach(async () => {
    await pool.query('TRUNCATE emo.users CASCADE');
    await pool.query('TRUNCATE emo.anonymise_queue, emo.usage_rollups');
    warehouse.failWith = null;
    warehouse.anonymised = [];
    admin.deleted = [];
  });

  it('creates the user on first POST and returns the same user on the second, bumping last_seen_at', async () => {
    const first = await signUp('u1');
    expect(first.statusCode).toBe(200);
    expect(first.json()).toEqual({
      user: { uid: 'u1', email: 'u1@example.com', displayName: 'User u1', preferredName: null, addressForm: 'neutral', language: null, state: null, city: null },
      plan: 'FREE',
      planSource: 'free',
      planExpiresAt: null,
      limits: { dailyTurns: 10, liveTurnsPerDay: 0, monthlyBudgetInr: 50, webAnswersPerDay: 0, cabinMembers: 1, savedPlaces: 2, fullMemory: false, priority: false, allTools: false },
      banned: false,
    });
    await pool.query("UPDATE emo.users SET last_seen_at = now() - interval '1 day' WHERE id = 'u1'");
    const before = (await pool.query('SELECT last_seen_at FROM emo.users WHERE id = $1', ['u1'])).rows[0].last_seen_at as Date;
    const second = await signUp('u1');
    expect(second.statusCode).toBe(200);
    expect(second.json().user.uid).toBe('u1');
    const rows = (await pool.query('SELECT last_seen_at FROM emo.users')).rows;
    expect(rows).toHaveLength(1);
    expect((rows[0].last_seen_at as Date).getTime()).toBeGreaterThan(before.getTime());
  });

  it('rejects missing and invalid tokens with 401 INVALID_TOKEN', async () => {
    for (const headers of [{}, { authorization: 'Bearer garbage' }, { authorization: 'Basic abc' }]) {
      const res = await app.inject({ method: 'POST', url: '/v1/me', headers });
      expect(res.statusCode).toBe(401);
      expect(res.json().code).toBe('INVALID_TOKEN');
    }
  });

  it('returns 404 ACCOUNT_NOT_FOUND on other routes for a uid with no users row, without creating one', async () => {
    const calls = [
      call('PUT', '/v1/me/region', 'ghost', { state: 'Maharashtra', city: 'Pune' }),
      call('PATCH', '/v1/me', 'ghost', { language: 'hindi' }),
      call('PUT', '/v1/me/device', 'ghost', { fcmToken: 't', appVersion: '1.0' }),
      call('DELETE', '/v1/me', 'ghost'),
    ];
    for (const res of await Promise.all(calls)) {
      expect(res.statusCode).toBe(404);
      expect(res.json().code).toBe('ACCOUNT_NOT_FOUND');
    }
    expect((await pool.query('SELECT 1 FROM emo.users')).rowCount).toBe(0);
  });

  it('returns 403 ACCOUNT_SUSPENDED for a banned user on POST and other routes, but lets them delete the account', async () => {
    await signUp('bad');
    await pool.query("UPDATE emo.users SET banned_at = now(), ban_reason = 'abuse' WHERE id = 'bad'");
    for (const res of [await signUp('bad'), await call('PUT', '/v1/me/region', 'bad', { state: 'Goa', city: 'Panaji' }), await call('PATCH', '/v1/me', 'bad', { language: 'hindi' })]) {
      expect(res.statusCode).toBe(403);
      expect(res.json().code).toBe('ACCOUNT_SUSPENDED');
    }
    expect((await call('DELETE', '/v1/me', 'bad')).statusCode).toBe(204);
  });

  it('stores region state and city, and rejects coordinates', async () => {
    await signUp('u1');
    const ok = await call('PUT', '/v1/me/region', 'u1', { state: 'Maharashtra', city: 'Pune' });
    expect(ok.statusCode).toBe(204);
    const row = (await pool.query('SELECT state, city, region_updated_at FROM emo.users WHERE id = $1', ['u1'])).rows[0];
    expect(row.state).toBe('Maharashtra');
    expect(row.city).toBe('Pune');
    expect(row.region_updated_at).not.toBeNull();
    const bad = await call('PUT', '/v1/me/region', 'u1', { state: 'Maharashtra', city: 'Pune', lat: 18.5, lng: 73.8 });
    expect(bad.statusCode).toBe(400);
    expect(bad.json().code).toBe('VALIDATION_FAILED');
  });

  it('stores profile fields on PATCH and rejects an unknown address form', async () => {
    await signUp('u1');
    const ok = await call('PATCH', '/v1/me', 'u1', { preferredName: 'Amit', addressForm: 'feminine', language: 'hinglish' });
    expect(ok.statusCode).toBe(200);
    expect(ok.json().user).toMatchObject({ preferredName: 'Amit', addressForm: 'feminine', language: 'hinglish' });
    const row = (await pool.query('SELECT preferred_name, address_form, language FROM emo.users WHERE id = $1', ['u1'])).rows[0];
    expect(row).toEqual({ preferred_name: 'Amit', address_form: 'feminine', language: 'hinglish' });
    const bad = await call('PATCH', '/v1/me', 'u1', { addressForm: 'female' });
    expect(bad.statusCode).toBe(400);
  });

  it('moves a device token to the second user that registers it', async () => {
    await signUp('u1');
    await signUp('u2');
    expect((await call('PUT', '/v1/me/device', 'u1', { fcmToken: 'tok-x', appVersion: '1.0' })).statusCode).toBe(204);
    expect((await call('PUT', '/v1/me/device', 'u2', { fcmToken: 'tok-x', appVersion: '1.1' })).statusCode).toBe(204);
    const rows = (await pool.query('SELECT user_id, app_version FROM emo.devices WHERE fcm_token = $1', ['tok-x'])).rows;
    expect(rows).toEqual([{ user_id: 'u2', app_version: '1.1' }]);
  });

  it('forgets a device on sign-out: only the caller\'s own row for that token, also for a banned user', async () => {
    await signUp('u1');
    await signUp('u2');
    await call('PUT', '/v1/me/device', 'u1', { fcmToken: 'tok-a', appVersion: '1.0' });
    await call('PUT', '/v1/me/device', 'u1', { fcmToken: 'tok-b', appVersion: '1.0' });
    await call('PUT', '/v1/me/device', 'u2', { fcmToken: 'tok-c', appVersion: '1.0' });
    // Someone else's token is left alone, and an unknown token is not an error (sign-out must not stall).
    expect((await call('DELETE', '/v1/me/device', 'u1', { fcmToken: 'tok-c' })).statusCode).toBe(204);
    expect((await call('DELETE', '/v1/me/device', 'u1', { fcmToken: 'never-registered' })).statusCode).toBe(204);
    await pool.query("UPDATE emo.users SET banned_at = now(), ban_reason = 'abuse' WHERE id = 'u1'");
    expect((await call('DELETE', '/v1/me/device', 'u1', { fcmToken: 'tok-a' })).statusCode).toBe(204);
    const rows = (await pool.query('SELECT user_id, fcm_token FROM emo.devices ORDER BY fcm_token')).rows;
    expect(rows).toEqual([{ user_id: 'u1', fcm_token: 'tok-b' }, { user_id: 'u2', fcm_token: 'tok-c' }]);
    expect((await call('DELETE', '/v1/me/device', 'u1', { fcmToken: '' })).statusCode).toBe(400);
  });

  it('deletes the account: 204, user and devices gone, warehouse anonymised, Firebase user deleted', async () => {
    await signUp('u1');
    await call('PUT', '/v1/me/device', 'u1', { fcmToken: 'tok-y', appVersion: '1.0' });
    const res = await call('DELETE', '/v1/me', 'u1');
    expect(res.statusCode).toBe(204);
    expect((await pool.query('SELECT 1 FROM emo.users')).rowCount).toBe(0);
    expect((await pool.query('SELECT 1 FROM emo.devices')).rowCount).toBe(0);
    expect(warehouse.anonymised).toEqual(['u1']);
    expect(admin.deleted).toEqual(['u1']);
  });

  it('keeps the anonymise queue row even when the inline anonymisation succeeds, for telemetry that arrives later', async () => {
    await signUp('u1');
    expect((await call('DELETE', '/v1/me', 'u1')).statusCode).toBe(204);
    expect(warehouse.anonymised).toEqual(['u1']);
    expect((await pool.query('SELECT user_id, attempts, last_error FROM emo.anonymise_queue')).rows).toEqual([{ user_id: 'u1', attempts: 0, last_error: null }]);
  });

  it('leaves no row behind for the uid in users, devices, subscriptions, plan_grants, sync_records or usage_rollups', async () => {
    await signUp('u1');
    await signUp('u2');
    await call('PUT', '/v1/me/device', 'u1', { fcmToken: 'tok-z', appVersion: '1.0' });
    await pool.query("INSERT INTO emo.subscriptions (user_id, product_id, purchase_token, state) VALUES ('u1','emo_plus','pt-u1','ACTIVE')");
    await pool.query("INSERT INTO emo.plan_grants (user_id, plan) VALUES ('u1','PRO')");
    await pool.query("INSERT INTO emo.sync_records (user_id, kind, id, payload, updated_at, server_updated_at) VALUES ('u1','pet',gen_random_uuid(),'{}',now(),now())");
    await pool.query("INSERT INTO emo.usage_rollups (user_id, month, cost_inr) VALUES ('u1','2026-12',5), ('u1','2026-11',3), ('u2','2026-12',1)");
    expect((await call('DELETE', '/v1/me', 'u1')).statusCode).toBe(204);
    for (const table of ['users', 'devices', 'subscriptions', 'plan_grants', 'sync_records', 'usage_rollups']) {
      const column = table === 'users' ? 'id' : 'user_id';
      expect([table, (await pool.query(`SELECT 1 FROM emo.${table} WHERE ${column} = 'u1'`)).rowCount]).toEqual([table, 0]);
    }
    expect((await pool.query("SELECT 1 FROM emo.usage_rollups WHERE user_id = 'u2'")).rowCount).toBe(1);
  });

  it('still deletes (204) and queues the uid when the warehouse rejects the anonymisation', async () => {
    await signUp('u1');
    warehouse.failWith = new Error('UPDATE not supported on streaming buffer');
    expect((await call('DELETE', '/v1/me', 'u1')).statusCode).toBe(204);
    expect((await pool.query('SELECT 1 FROM emo.users')).rowCount).toBe(0);
    expect(admin.deleted).toEqual(['u1']);
    const q = (await pool.query('SELECT user_id, attempts, last_error FROM emo.anonymise_queue')).rows;
    expect(q).toEqual([{ user_id: 'u1', attempts: 1, last_error: 'UPDATE not supported on streaming buffer' }]);
  });
});
