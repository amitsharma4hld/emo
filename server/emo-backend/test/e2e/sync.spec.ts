import { randomUUID } from 'node:crypto';
import type { NestFastifyApplication } from '@nestjs/platform-fastify';
import { Pool } from 'pg';
import { createApp } from '../../src/app.factory';
import { CLOCK, type Clock, FIREBASE_VERIFIER } from '../../src/common/tokens';
import { runMigrations } from '../../src/database/migrate';
import { FakeFirebaseVerifier } from '../fakes/firebase';

describe('/v1/sync', () => {
  let app: NestFastifyApplication;
  let pool: Pool;
  let nowMs = Date.parse('2026-12-10T10:00:00.000Z');
  const clock: Clock = { now: () => new Date(nowMs) };
  const iso = (offsetMs = 0) => new Date(nowMs + offsetMs).toISOString();

  const call = (method: 'POST' | 'GET', url: string, uid: string | null, payload?: unknown) =>
    app.inject({ method, url, headers: uid ? { authorization: `Bearer tok-${uid}` } : {}, ...(payload !== undefined ? { payload: payload as object } : {}) });
  const signUp = (uid: string) => call('POST', '/v1/me', uid);
  const push = (uid: string, records: unknown[]) => call('POST', '/v1/sync/push', uid, { records });
  const pull = (uid: string, since?: string) => call('GET', `/v1/sync/pull${since ? `?since=${encodeURIComponent(since)}` : ''}`, uid);
  const rec = (over: Record<string, unknown> = {}) => ({ kind: 'pet', id: randomUUID(), payload: { name: 'Bruno' }, updatedAt: iso(-1000), deleted: false, ...over });

  beforeAll(async () => {
    pool = new Pool({ connectionString: process.env.DATABASE_URL });
    await pool.query('DROP SCHEMA IF EXISTS emo CASCADE');
    await pool.query('DROP SCHEMA IF EXISTS drizzle CASCADE');
    await runMigrations(process.env.DATABASE_URL!);
    app = await createApp({ [FIREBASE_VERIFIER]: new FakeFirebaseVerifier(), [CLOCK]: clock });
    await app.init();
    await app.getHttpAdapter().getInstance().ready();
  });
  afterAll(async () => {
    await app.close();
    await pool.end();
  });
  beforeEach(async () => {
    await pool.query('TRUNCATE emo.users CASCADE');
    nowMs = Date.parse('2026-12-10T10:00:00.000Z');
    await signUp('u1');
    await signUp('u2');
  });

  it('push then pull returns the record', async () => {
    const r = rec();
    const res = await push('u1', [r]);
    expect(res.statusCode).toBe(200);
    expect(res.json()).toEqual({ accepted: [r.id], rejected: [] });
    const got = (await pull('u1')).json();
    expect(got.records).toEqual([r]);
    expect(got.more).toBe(false);
    expect(got.serverTime).toBe(iso());
    expect(typeof got.nextSince).toBe('string');
  });

  it('rejects an older or equal updatedAt with the server copy, and keeps the stored row', async () => {
    const r = rec({ payload: { name: 'new' } });
    await push('u1', [r]);
    const older = { ...r, payload: { name: 'old' }, updatedAt: iso(-5000) };
    const equal = { ...r, payload: { name: 'same' } };
    for (const incoming of [older, equal]) {
      const res = (await push('u1', [incoming])).json();
      expect(res.accepted).toEqual([]);
      expect(res.rejected).toEqual([r]);
    }
    expect((await pull('u1')).json().records[0].payload).toEqual({ name: 'new' });
  });

  it('a newer record wins and a newer tombstone deletes the row on pull', async () => {
    const r = rec();
    await push('u1', [r]);
    const tomb = { ...r, payload: {}, updatedAt: iso(-10), deleted: true };
    expect((await push('u1', [tomb])).json().accepted).toEqual([r.id]);
    const records = (await pull('u1')).json().records;
    expect(records).toEqual([tomb]);
  });

  it('rejects an older tombstone against a newer row', async () => {
    const r = rec();
    await push('u1', [r]);
    const res = (await push('u1', [{ ...r, payload: {}, updatedAt: iso(-9000), deleted: true }])).json();
    expect(res.rejected).toEqual([r]);
  });

  it('rejects a cabin_member payload with an embedding or unknown field, writing nothing', async () => {
    const good = rec();
    const bad = rec({ kind: 'cabin_member', payload: { name: 'Asha', relationship: null, faceRegistered: true, embedding: [0.1] } });
    const res = await push('u1', [good, bad]);
    expect(res.statusCode).toBe(400);
    expect(res.json().code).toBe('VALIDATION_FAILED');
    expect((await pull('u1')).json().records).toEqual([]);
  });

  it.each([
    ['top-level embedding', { name: 'Asha', embedding: [0.1] }],
    ['nested faceVector', { owner: { faceVector: [0.1] } }],
    ['thumbnail inside an array', { photos: [{ caption: 'x', ThumbnailPath: '/a.jpg' }] }],
    ['FACE in any case', { meta: { deep: { surfaceFACE: true } } }],
  ])('rejects a non-cabin payload with a face-like key (%s): the whole push, writing nothing', async (_n, payload) => {
    const res = await push('u1', [rec(), rec({ kind: 'person', payload })]);
    expect(res.statusCode).toBe(400);
    expect(res.json().code).toBe('VALIDATION_FAILED');
    expect((await pull('u1')).json().records).toEqual([]);
  });

  it('accepts face-like words in values, only keys are checked', async () => {
    expect((await push('u1', [rec({ kind: 'memory_fact', payload: { text: 'likes the embedding of thumbnails on a face' } })])).statusCode).toBe(200);
  });

  it('accepts a 2 MB push (above the 1 MB default body limit) and refuses one over 6 MB with 413', async () => {
    const big = Array.from({ length: 280 }, () => rec({ payload: { blob: 'x'.repeat(7 * 1024) } }));
    const body = JSON.stringify({ records: big });
    expect(Buffer.byteLength(body)).toBeGreaterThan(2 * 1024 * 1024 - 100_000);
    const res = await push('u1', big);
    expect(res.statusCode).toBe(200);
    expect(res.json().accepted).toHaveLength(280);
    const huge = await app.inject({
      method: 'POST',
      url: '/v1/sync/push',
      headers: { authorization: 'Bearer tok-u1', 'content-type': 'application/json' },
      payload: JSON.stringify({ records: [], pad: 'x'.repeat(6 * 1024 * 1024 + 10) }),
    });
    expect(huge.statusCode).toBe(413);
    expect(huge.json().code).toBe('PAYLOAD_TOO_LARGE');
  });

  it('accepts a valid cabin_member and a tombstone with an empty payload', async () => {
    const m = rec({ kind: 'cabin_member', payload: { name: 'Asha', relationship: null, faceRegistered: false } });
    const t = rec({ kind: 'cabin_member', payload: {}, deleted: true });
    expect((await push('u1', [m, t])).json().accepted).toEqual([m.id, t.id]);
  });

  it('rejects a tombstone with a non-empty payload, writing nothing', async () => {
    const bads = [
      rec({ kind: 'cabin_member', deleted: true, payload: { embedding: [0.1], thumbnail: 'abc' } }),
      rec({ kind: 'pet', deleted: true, payload: { name: 'Bruno' } }),
    ];
    for (const bad of bads) {
      const res = await push('u1', [rec(), bad]);
      expect(res.statusCode).toBe(400);
      expect(res.json().code).toBe('VALIDATION_FAILED');
    }
    expect((await pull('u1')).json().records).toEqual([]);
  });

  it('accepts an empty-payload tombstone for every kind and serves it back with payload {}', async () => {
    const kinds = ['profile', 'pet', 'relationship', 'memory_fact', 'person', 'place', 'car', 'setting', 'cabin_member', 'onboarding'];
    const tombs = kinds.map((kind) => rec({ kind, payload: {}, deleted: true }));
    expect((await push('u1', tombs)).json().accepted).toHaveLength(10);
    const got = (await pull('u1')).json().records;
    expect(got).toHaveLength(10);
    for (const r of got) expect(r).toMatchObject({ payload: {}, deleted: true });
  });

  it.each([
    ['name too long', { name: 'x'.repeat(81), relationship: null, faceRegistered: false }],
    ['empty name', { name: '', relationship: null, faceRegistered: false }],
    ['relationship too long', { name: 'A', relationship: 'x'.repeat(41), faceRegistered: false }],
    ['missing faceRegistered', { name: 'A', relationship: null }],
  ])('rejects cabin_member with %s', async (_n, payload) => {
    expect((await push('u1', [rec({ kind: 'cabin_member', payload })])).statusCode).toBe(400);
  });

  it('rejects bad ids, kinds, timestamps, payload shapes and sizes with VALIDATION_FAILED', async () => {
    const bads = [
      rec({ id: 'nope' }),
      rec({ kind: 'bogus' }),
      rec({ updatedAt: '2026-12-10 10:00:00' }),
      rec({ updatedAt: '2026-12-10T10:00:00' }),
      rec({ payload: [] }),
      rec({ payload: null }),
      rec({ payload: { blob: 'x'.repeat(8 * 1024) } }),
    ];
    for (const bad of bads) {
      const res = await push('u1', [bad]);
      expect(res.statusCode).toBe(400);
      expect(res.json().code).toBe('VALIDATION_FAILED');
    }
    expect((await push('u1', [rec({ payload: { blob: 'x'.repeat(8 * 1024 - 20) } })])).statusCode).toBe(200);
  });

  it('rejects more than 500 records', async () => {
    const res = await push('u1', Array.from({ length: 501 }, () => rec()));
    expect(res.statusCode).toBe(400);
    expect(res.json().code).toBe('VALIDATION_FAILED');
  });

  it('rejects a record more than 5 minutes in the future with CLOCK_SKEW, writing nothing', async () => {
    const res = await push('u1', [rec(), rec({ updatedAt: iso(5 * 60 * 1000 + 1000) })]);
    expect(res.statusCode).toBe(400);
    expect(res.json().code).toBe('CLOCK_SKEW');
    expect((await pull('u1')).json().records).toEqual([]);
    expect((await push('u1', [rec({ updatedAt: iso(4 * 60 * 1000) })])).statusCode).toBe(200);
  });

  it('accepts offset timestamps and normalises them to UTC', async () => {
    const r = rec({ updatedAt: '2026-12-10T15:29:00.000+05:30' });
    expect((await push('u1', [r])).statusCode).toBe(200);
    expect((await pull('u1')).json().records[0].updatedAt).toBe('2026-12-10T09:59:00.000Z');
  });

  it("never shows another user's records, and the same id under two users is independent", async () => {
    const r = rec();
    await push('u1', [r]);
    expect((await pull('u2')).json().records).toEqual([]);
    expect((await push('u2', [{ ...r, payload: { name: 'mine' } }])).json().accepted).toEqual([r.id]);
    expect((await pull('u1')).json().records[0].payload).toEqual({ name: 'Bruno' });
  });

  it('pages 1000 at a time with more:true and nextSince, without skipping rows from one push', async () => {
    const all = Array.from({ length: 500 }, () => rec());
    const all2 = Array.from({ length: 501 }, () => rec());
    await push('u1', all);
    await push('u1', all2.slice(0, 500)); // same clock reading as the first push: must still not tie
    await push('u1', all2.slice(500));
    const seen: string[] = [];
    const first = (await pull('u1')).json();
    expect(first.records).toHaveLength(1000);
    expect(first.more).toBe(true);
    seen.push(...first.records.map((r: { id: string }) => r.id));
    const second = (await pull('u1', first.nextSince)).json();
    expect(second.more).toBe(false);
    expect(second.records).toHaveLength(1);
    seen.push(...second.records.map((r: { id: string }) => r.id));
    expect(new Set(seen).size).toBe(1001);
    const third = (await pull('u1', second.nextSince)).json();
    expect(third.records).toEqual([]);
    expect(third.nextSince).toBe(second.nextSince);
  });

  it('gives rows of one push distinct, increasing server_updated_at', async () => {
    await push('u1', [rec(), rec(), rec()]);
    const rows = (await pool.query('SELECT server_updated_at FROM emo.sync_records ORDER BY server_updated_at')).rows;
    expect(rows).toHaveLength(3);
    const { rows: distinct } = await pool.query('SELECT count(DISTINCT server_updated_at)::int AS n FROM emo.sync_records');
    expect(distinct[0].n).toBe(3);
  });

  it('keeps server_updated_at distinct across pushes made at the same clock reading', async () => {
    await push('u1', [rec(), rec()]);
    await push('u1', [rec(), rec()]);
    const { rows } = await pool.query('SELECT count(DISTINCT server_updated_at)::int AS n FROM emo.sync_records');
    expect(rows[0].n).toBe(4);
  });

  it('only returns rows changed since the cursor', async () => {
    const a = rec();
    await push('u1', [a]);
    const cursor = (await pull('u1')).json().nextSince;
    nowMs += 1000;
    const b = rec();
    await push('u1', [b]);
    expect((await pull('u1', cursor)).json().records.map((r: { id: string }) => r.id)).toEqual([b.id]);
  });

  it('requires auth, an existing account, and a non-banned account', async () => {
    expect((await push(null as never, [])).statusCode).toBe(401);
    for (const f of [() => push('ghost', [rec()]), () => pull('ghost')]) {
      const res = await f();
      expect(res.statusCode).toBe(404);
      expect(res.json().code).toBe('ACCOUNT_NOT_FOUND');
    }
    await pool.query("UPDATE emo.users SET banned_at = now() WHERE id = 'u1'");
    for (const f of [() => push('u1', [rec()]), () => pull('u1')]) {
      const res = await f();
      expect(res.statusCode).toBe(403);
      expect(res.json().code).toBe('ACCOUNT_SUSPENDED');
    }
  });

  it('deleting the account removes its synced data', async () => {
    await push('u1', [rec()]);
    expect((await call('GET', '/v1/me', 'u1')).statusCode).toBeDefined();
    await pool.query("DELETE FROM emo.users WHERE id = 'u1'");
    expect((await pool.query('SELECT 1 FROM emo.sync_records')).rowCount).toBe(0);
  });

  it('rejects a malformed since', async () => {
    expect((await pull('u1', 'yesterday')).statusCode).toBe(400);
  });
});
