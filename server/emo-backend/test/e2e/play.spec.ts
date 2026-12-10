import { Logger } from '@nestjs/common';
import type { NestFastifyApplication } from '@nestjs/platform-fastify';
import { Pool } from 'pg';
import { createApp } from '../../src/app.factory';
import { BIGQUERY, FIREBASE_ADMIN, FIREBASE_VERIFIER, PLAY_CLIENT, RTDN_VERIFIER } from '../../src/common/tokens';
import { runMigrations } from '../../src/database/migrate';
import { FakeUsageWarehouse } from '../fakes/bigquery';
import { FakeFirebaseAdmin, FakeFirebaseVerifier } from '../fakes/firebase';
import { FakePlayClient, FakeRtdnVerifier } from '../fakes/play';

describe('Play verification and RTDN', () => {
  let app: NestFastifyApplication;
  let pool: Pool;
  const play = new FakePlayClient();

  const post = (url: string, uid: string | null, payload: unknown) =>
    app.inject({ method: 'POST', url, headers: uid ? { authorization: `Bearer tok-${uid}` } : {}, payload: payload as object });
  const signUp = (uid: string) => post('/v1/me', uid, undefined);
  const verify = (uid: string | null, purchaseToken: unknown) => post('/v1/subscriptions/verify', uid, { purchaseToken });
  const me = async (uid: string) => (await post('/v1/me', uid, undefined)).json();
  const rtdn = (body: unknown, auth: string | null = 'Bearer ok') =>
    app.inject({ method: 'POST', url: '/v1/play/rtdn', headers: auth ? { authorization: auth } : {}, payload: body as object });
  const push = (message: object, auth?: string | null) =>
    rtdn({ message: { data: Buffer.from(JSON.stringify(message)).toString('base64'), messageId: '1' }, subscription: 's' }, auth);
  const subRows = async () => (await pool.query('SELECT user_id, purchase_token, state, auto_renewing FROM emo.subscriptions ORDER BY id')).rows;

  beforeAll(async () => {
    pool = new Pool({ connectionString: process.env.DATABASE_URL });
    await pool.query('DROP SCHEMA IF EXISTS emo CASCADE');
    await pool.query('DROP SCHEMA IF EXISTS drizzle CASCADE');
    await runMigrations(process.env.DATABASE_URL!);
    app = await createApp({
      [FIREBASE_VERIFIER]: new FakeFirebaseVerifier(),
      [FIREBASE_ADMIN]: new FakeFirebaseAdmin(),
      [BIGQUERY]: new FakeUsageWarehouse(),
      [PLAY_CLIENT]: play,
      [RTDN_VERIFIER]: new FakeRtdnVerifier(),
    });
    await app.init();
    await app.getHttpAdapter().getInstance().ready();
  });

  afterAll(async () => {
    await app.close();
    await pool.end();
  });

  beforeEach(async () => {
    await pool.query('TRUNCATE emo.users CASCADE');
    play.subs.clear();
    play.acknowledged = [];
    play.ackFailWith = null;
  });

  it('verifies an ACTIVE emo_plus token: stored, acknowledged once, plan PLUS', async () => {
    await signUp('u1');
    play.set('t1');
    const res = await verify('u1', 't1');
    expect(res.statusCode).toBe(200);
    expect(res.json()).toMatchObject({ plan: 'PLUS', planSource: 'play' });
    expect(await subRows()).toEqual([{ user_id: 'u1', purchase_token: 't1', state: 'ACTIVE', auto_renewing: true }]);
    expect(play.acknowledged).toEqual(['t1']);
    expect((await me('u1')).plan).toBe('PLUS');
  });

  it('re-verifying the same token by the same user is idempotent and does not acknowledge again', async () => {
    await signUp('u1');
    play.set('t1');
    expect((await verify('u1', 't1')).statusCode).toBe(200);
    play.subs.get('t1')!.autoRenewing = false;
    const again = await verify('u1', 't1');
    expect(again.statusCode).toBe(200);
    expect(again.json().plan).toBe('PLUS');
    expect(play.acknowledged).toEqual(['t1']);
    expect(await subRows()).toEqual([{ user_id: 'u1', purchase_token: 't1', state: 'ACTIVE', auto_renewing: false }]);
  });

  it('does not acknowledge a token that is not ACTIVE or IN_GRACE_PERIOD', async () => {
    await signUp('u1');
    play.set('t1', { state: 'ON_HOLD' });
    expect((await verify('u1', 't1')).statusCode).toBe(200);
    expect(play.acknowledged).toEqual([]);
    expect((await me('u1')).plan).toBe('FREE');
  });

  it('gives a second user 409 PURCHASE_OWNED_BY_ANOTHER_ACCOUNT and leaves the first on PLUS', async () => {
    await signUp('u1');
    await signUp('u2');
    play.set('t1');
    expect((await verify('u1', 't1')).statusCode).toBe(200);
    const res = await verify('u2', 't1');
    expect(res.statusCode).toBe(409);
    expect(res.json().code).toBe('PURCHASE_OWNED_BY_ANOTHER_ACCOUNT');
    expect((await me('u1')).plan).toBe('PLUS');
    expect((await me('u2')).plan).toBe('FREE');
    expect((await subRows()).map((r) => r.user_id)).toEqual(['u1']);
  });

  it('on an upgrade, expires the stored linked token and stores the new one for the same user', async () => {
    await signUp('u1');
    play.set('old');
    await verify('u1', 'old');
    play.set('new', { productId: 'emo_pro', linkedPurchaseToken: 'old' });
    const res = await verify('u1', 'new');
    expect(res.statusCode).toBe(200);
    expect(res.json().plan).toBe('PRO');
    expect(await subRows()).toEqual([
      { user_id: 'u1', purchase_token: 'old', state: 'EXPIRED', auto_renewing: true },
      { user_id: 'u1', purchase_token: 'new', state: 'ACTIVE', auto_renewing: true },
    ]);
  });

  it('rejects an unknown product with 400 UNKNOWN_PRODUCT and stores nothing', async () => {
    await signUp('u1');
    play.set('t1', { productId: 'something_else' });
    const res = await verify('u1', 't1');
    expect(res.statusCode).toBe(400);
    expect(res.json().code).toBe('UNKNOWN_PRODUCT');
    expect(await subRows()).toEqual([]);
    expect(play.acknowledged).toEqual([]);
  });

  it('rejects a token Play does not know with 400 INVALID_PURCHASE', async () => {
    await signUp('u1');
    const res = await verify('u1', 'nope');
    expect(res.statusCode).toBe(400);
    expect(res.json().code).toBe('INVALID_PURCHASE');
  });

  it('validates the body, the Firebase token, the account and the ban', async () => {
    await signUp('u1');
    for (const body of [{}, { purchaseToken: '' }, { purchaseToken: 'x'.repeat(4097) }, { purchaseToken: 't', extra: 1 }]) {
      expect((await post('/v1/subscriptions/verify', 'u1', body)).statusCode).toBe(400);
    }
    expect((await verify(null, 't1')).statusCode).toBe(401);
    play.set('t1');
    const ghost = await verify('ghost', 't1');
    expect(ghost.statusCode).toBe(404);
    expect(ghost.json().code).toBe('ACCOUNT_NOT_FOUND');
    await pool.query("UPDATE emo.users SET banned_at = now() WHERE id = 'u1'");
    const banned = await verify('u1', 't1');
    expect(banned.statusCode).toBe(403);
    expect(banned.json().code).toBe('ACCOUNT_SUSPENDED');
    expect(await subRows()).toEqual([]);
  });

  describe('RTDN', () => {
    const subscriptionMessage = (notificationType: number, purchaseToken: string) => ({
      version: '1.0',
      packageName: 'com.amit.emopal',
      eventTimeMillis: '1',
      subscriptionNotification: { version: '1.0', notificationType, purchaseToken, subscriptionId: 'emo_plus' },
    });

    it('rejects a bad or missing OIDC bearer with 401 and changes nothing', async () => {
      await signUp('u1');
      play.set('t1');
      await verify('u1', 't1');
      play.subs.get('t1')!.state = 'REVOKED';
      for (const auth of ['Bearer bad', null]) {
        const res = await push(subscriptionMessage(12, 't1'), auth);
        expect(res.statusCode).toBe(401);
      }
      expect((await subRows())[0].state).toBe('ACTIVE');
      expect((await me('u1')).plan).toBe('PLUS');
    });

    it('SUBSCRIPTION_REVOKED re-fetches the subscription: state REVOKED, plan FREE', async () => {
      await signUp('u1');
      play.set('t1');
      await verify('u1', 't1');
      play.subs.get('t1')!.state = 'REVOKED';
      const res = await push(subscriptionMessage(12, 't1'));
      expect(res.statusCode).toBe(204);
      expect((await subRows())[0].state).toBe('REVOKED');
      expect((await me('u1')).plan).toBe('FREE');
    });

    it('a renewal updates expiry and auto-renew from the re-fetched subscription', async () => {
      await signUp('u1');
      play.set('t1');
      await verify('u1', 't1');
      const later = new Date(Date.now() + 60 * 86_400_000);
      Object.assign(play.subs.get('t1')!, { expiresAt: later, autoRenewing: false, state: 'CANCELED' });
      expect((await push(subscriptionMessage(3, 't1'))).statusCode).toBe(204);
      const row = (await pool.query('SELECT state, expires_at, auto_renewing FROM emo.subscriptions')).rows[0];
      expect(row.state).toBe('CANCELED');
      expect(row.auto_renewing).toBe(false);
      expect((row.expires_at as Date).getTime()).toBe(later.getTime());
    });

    it('a voided purchase marks the row REVOKED even when Play no longer returns it', async () => {
      await signUp('u1');
      play.set('t1');
      await verify('u1', 't1');
      play.subs.delete('t1');
      const res = await push({ packageName: 'com.amit.emopal', voidedPurchaseNotification: { purchaseToken: 't1', orderId: 'o', productType: 1, refundType: 1 } });
      expect(res.statusCode).toBe(204);
      expect((await subRows())[0].state).toBe('REVOKED');
      expect((await me('u1')).plan).toBe('FREE');
    });

    it('a voided purchase asks Play, stores what it returns, but forces REVOKED', async () => {
      await signUp('u1');
      play.set('t1');
      await verify('u1', 't1');
      const later = new Date(Date.now() + 90 * 86_400_000);
      Object.assign(play.subs.get('t1')!, { state: 'ACTIVE', expiresAt: later, autoRenewing: false });
      const res = await push({ voidedPurchaseNotification: { purchaseToken: 't1', orderId: 'o' } });
      expect(res.statusCode).toBe(204);
      const row = (await pool.query('SELECT state, expires_at, auto_renewing FROM emo.subscriptions')).rows[0];
      expect(row.state).toBe('REVOKED');
      expect(row.auto_renewing).toBe(false);
      expect((row.expires_at as Date).getTime()).toBe(later.getTime());
    });

    it('acknowledges on a notification when the first acknowledge failed (Play refunds unacknowledged purchases after 3 days)', async () => {
      const warned = jest.spyOn(Logger.prototype, 'warn').mockImplementation(() => undefined);
      await signUp('u1');
      play.set('t1');
      play.ackFailWith = new Error('play 503');
      expect((await verify('u1', 't1')).statusCode).toBe(200);
      expect(play.acknowledged).toEqual([]);
      expect(play.subs.get('t1')!.acknowledged).toBe(false);
      expect((await push(subscriptionMessage(2, 't1'))).statusCode).toBe(204); // ack still failing: logged, not fatal
      expect(warned).toHaveBeenCalled();
      play.ackFailWith = null;
      expect((await push(subscriptionMessage(2, 't1'))).statusCode).toBe(204);
      expect(play.acknowledged).toEqual(['t1']);
      expect((await push(subscriptionMessage(2, 't1'))).statusCode).toBe(204); // already acknowledged: not again
      expect(play.acknowledged).toEqual(['t1']);
      warned.mockRestore();
    });

    it('does not acknowledge on a notification for an unacknowledged purchase that is not ACTIVE/IN_GRACE_PERIOD or is voided', async () => {
      await signUp('u1');
      play.set('t1', { state: 'ON_HOLD' });
      await verify('u1', 't1');
      expect((await push(subscriptionMessage(5, 't1'))).statusCode).toBe(204);
      play.subs.get('t1')!.state = 'ACTIVE';
      expect((await push({ voidedPurchaseNotification: { purchaseToken: 't1', orderId: 'o' } })).statusCode).toBe(204);
      expect(play.acknowledged).toEqual([]);
      play.subs.get('t1')!.state = 'IN_GRACE_PERIOD';
      expect((await push(subscriptionMessage(6, 't1'))).statusCode).toBe(204);
      expect(play.acknowledged).toEqual(['t1']);
    });

    it('an unknown token returns 204 and stores nothing', async () => {
      play.set('stranger');
      const res = await push(subscriptionMessage(4, 'stranger'));
      expect(res.statusCode).toBe(204);
      expect(await subRows()).toEqual([]);
    });

    it('a test notification is a 204 no-op', async () => {
      const res = await push({ version: '1.0', packageName: 'com.amit.emopal', eventTimeMillis: '1', testNotification: { version: '1.0' } });
      expect(res.statusCode).toBe(204);
    });

    it('a malformed body with a valid bearer returns 204, not a retry-forever error', async () => {
      for (const body of [{}, { message: { data: '%%%not-base64-json' } }, { message: { data: Buffer.from('[1]').toString('base64') } }, { message: { data: Buffer.from('{}').toString('base64') } }]) {
        expect((await rtdn(body)).statusCode).toBe(204);
      }
    });
  });
});
