import { mkdtemp, readdir, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { Logger } from '@nestjs/common';
import { drizzle } from 'drizzle-orm/node-postgres';
import { Pool } from 'pg';
import { loadEnv } from '../../src/config/env';
import { runMigrations } from '../../src/database/migrate';
import * as schema from '../../src/database/schema';
import { DailyJob } from '../../src/jobs/daily.job';
import { UsageRollupJob } from '../../src/jobs/usage-rollup.job';
import { FakeUsageWarehouse } from '../fakes/bigquery';

describe('DailyJob and UsageRollupJob', () => {
  let pool: Pool;
  let dir: string;
  let warehouse: FakeUsageWarehouse;
  let dumped: Array<{ url: string; file: string }>;
  let dumpError: Error | null;
  const now = new Date('2026-12-10T02:00:00Z'); // 07:30 IST, 2026-12-10
  const clock = { now: () => now };
  const dumper = {
    dump: async (url: string, file: string) => {
      if (dumpError) throw dumpError;
      dumped.push({ url, file });
      await writeFile(file, 'dump');
    },
  };
  const build = () => {
    const env = loadEnv({ ...process.env, BACKUP_DIR: dir, APP_ENV: 'dev' });
    const db = drizzle(pool, { schema });
    return { daily: new DailyJob(db, env, clock, warehouse, dumper), rollup: new UsageRollupJob(db, clock, warehouse) };
  };
  const lastRun = async (name: string) => (await pool.query('SELECT * FROM emo.job_runs WHERE name = $1 ORDER BY id DESC LIMIT 1', [name])).rows[0];

  beforeAll(async () => {
    pool = new Pool({ connectionString: process.env.DATABASE_URL });
    await pool.query('DROP SCHEMA IF EXISTS emo CASCADE');
    await pool.query('DROP SCHEMA IF EXISTS drizzle CASCADE');
    await runMigrations(process.env.DATABASE_URL!);
  });
  afterAll(async () => {
    await pool.end();
  });
  beforeEach(async () => {
    jest.spyOn(Logger.prototype, 'error').mockImplementation(() => undefined);
    dir = await mkdtemp(join(tmpdir(), 'emo-backup-'));
    warehouse = new FakeUsageWarehouse();
    dumped = [];
    dumpError = null;
    await pool.query('TRUNCATE emo.job_runs, emo.anonymise_queue, emo.usage_rollups');
  });
  afterEach(async () => {
    jest.restoreAllMocks();
    await rm(dir, { recursive: true, force: true });
  });

  it('writes today\'s dump, removes a 15-day-old one and keeps a 13-day-old one', async () => {
    await writeFile(join(dir, 'emo-dev-2026-11-25.dump'), 'old'); // 15 days
    await writeFile(join(dir, 'emo-dev-2026-11-27.dump'), 'recent'); // 13 days
    await writeFile(join(dir, 'emo-prod-2026-01-01.dump'), 'other env');
    await writeFile(join(dir, 'notes.txt'), 'unrelated');
    const result = await build().daily.run();
    expect(result.ok).toBe(true);
    expect((await readdir(dir)).sort()).toEqual(['emo-dev-2026-11-27.dump', 'emo-dev-2026-12-10.dump', 'emo-prod-2026-01-01.dump', 'notes.txt']);
    expect(dumped).toHaveLength(1);
    expect(dumped[0]!.file).toBe(join(dir, 'emo-dev-2026-12-10.dump.tmp')); // renamed to .dump on success
    expect(dumped[0]!.url).toBe(process.env.DATABASE_URL);
    const row = await lastRun('daily');
    expect(row.ok).toBe(true);
    expect(row.finished_at).not.toBeNull();
  });

  it('records ok:false naming the backup step and throws nothing when the dump fails', async () => {
    dumpError = new Error(`pg_dump failed for ${process.env.DATABASE_URL}`);
    const result = await build().daily.run();
    expect(result.ok).toBe(false);
    const row = await lastRun('daily');
    expect(row.ok).toBe(false);
    expect(row.detail).toContain('backup');
    expect(row.detail).not.toContain('emo_test@');
    expect(row.detail).not.toContain('emo_test');
  });

  it('drains the anonymise queue oldest first, deletes successes, counts failures, never stops on one', async () => {
    await pool.query("INSERT INTO emo.anonymise_queue (user_id, requested_at) VALUES ('u-new', '2026-12-09T00:00:00Z'), ('u-bad', '2026-12-01T00:00:00Z'), ('u-old', '2026-11-01T00:00:00Z')");
    const real = warehouse.anonymiseUser.bind(warehouse);
    warehouse.anonymiseUser = async (uid: string) => {
      if (uid === 'u-bad') throw new Error('x'.repeat(1000));
      return real(uid);
    };
    const result = await build().daily.run();
    expect(result.ok).toBe(true);
    expect(warehouse.anonymised).toEqual(['u-old', 'u-new']);
    const left = (await pool.query('SELECT * FROM emo.anonymise_queue')).rows;
    expect(left).toHaveLength(1);
    expect(left[0]).toMatchObject({ user_id: 'u-bad', attempts: 1 });
    expect(left[0].last_error.length).toBeLessThanOrEqual(300);
    expect((await lastRun('daily')).detail).toContain('anonymised 2');
    expect(dumped).toHaveLength(1); // the backup still ran
  });

  it('skips queue rows younger than 2 hours (a deleted user\'s token works for up to an hour) and processes older ones', async () => {
    const ago = (ms: number) => new Date(now.getTime() - ms).toISOString();
    await pool.query('INSERT INTO emo.anonymise_queue (user_id, requested_at) VALUES ($1, $2), ($3, $4), ($5, $6)', [
      'u-1h', ago(60 * 60_000),
      'u-119m', ago(119 * 60_000),
      'u-3h', ago(3 * 60 * 60_000),
    ]);
    await build().daily.run();
    expect(warehouse.anonymised).toEqual(['u-3h']);
    expect((await pool.query('SELECT user_id FROM emo.anonymise_queue ORDER BY user_id')).rows.map((r) => r.user_id)).toEqual(['u-119m', 'u-1h']);
  });

  it('deletes the usage_rollups of each user it anonymises (the hourly rollup may have recreated them)', async () => {
    await pool.query("INSERT INTO emo.anonymise_queue (user_id, requested_at) VALUES ('gone', '2026-12-09T00:00:00Z'), ('stuck', '2026-12-09T00:00:00Z')");
    await pool.query("INSERT INTO emo.usage_rollups (user_id, month, cost_inr) VALUES ('gone','2026-12',4), ('stuck','2026-12',2), ('alive','2026-12',1)");
    const real = warehouse.anonymiseUser.bind(warehouse);
    warehouse.anonymiseUser = async (uid: string) => {
      if (uid === 'stuck') throw new Error('streaming buffer');
      return real(uid);
    };
    await build().daily.run();
    expect((await pool.query('SELECT user_id FROM emo.usage_rollups ORDER BY user_id')).rows.map((r) => r.user_id)).toEqual(['alive', 'stuck']);
  });

  it('drains at most 100 queue rows per run', async () => {
    await pool.query("INSERT INTO emo.anonymise_queue (user_id, requested_at) SELECT 'q' || g, '2026-12-09T00:00:00Z' FROM generate_series(1, 105) g");
    await build().daily.run();
    expect(warehouse.anonymised).toHaveLength(100);
    expect((await pool.query('SELECT count(*)::int AS n FROM emo.anonymise_queue')).rows[0].n).toBe(5);
  });

  it('upserts the warehouse month-to-date into usage_rollups and records a warehouse error without throwing', async () => {
    warehouse.rows = [{ uid: 'a', month: '2026-12', turns: 5, liveTurns: 1, costInr: 12.5 }];
    const { rollup } = build();
    await rollup.run();
    warehouse.rows = [{ uid: 'a', month: '2026-12', turns: 9, liveTurns: 2, costInr: 20.25 }, { uid: 'b', month: '2026-12', turns: 1, liveTurns: 0, costInr: 0 }];
    await rollup.run();
    const rows = (await pool.query('SELECT user_id, month, turns, live_turns, cost_inr::float AS cost, updated_at FROM emo.usage_rollups ORDER BY user_id')).rows;
    expect(rows).toHaveLength(2);
    expect(rows[0]).toMatchObject({ user_id: 'a', month: '2026-12', turns: 9, live_turns: 2, cost: 20.25 });
    expect(rows[0].updated_at.toISOString()).toBe(now.toISOString());
    warehouse.monthToDate = async () => {
      throw new Error('bq down');
    };
    await expect(rollup.run()).resolves.toBeUndefined();
    const row = await lastRun('usage-rollup');
    expect(row.ok).toBe(false);
    expect(row.detail).toContain('bq down');
  });
});
