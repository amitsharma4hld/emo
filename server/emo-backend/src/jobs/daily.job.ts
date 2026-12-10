import { Inject, Injectable, Logger } from '@nestjs/common';
import { asc, eq, lt, sql } from 'drizzle-orm';
import type { UsageWarehouse } from '../bigquery/bigquery';
import { BIGQUERY, CLOCK, type Clock, DUMPER } from '../common/tokens';
import { ENV, type Env } from '../config/env';
import { resolveDatabaseUrl } from '../database/connection';
import { DB, type Database } from '../database/database.module';
import { anonymiseQueue, usageRollups } from '../database/schema';
import { backup, type Dumper } from './backup';
import { recordJobRun, safeMessage, urlPassword } from './job-runs';

export const ANONYMISE_BATCH = 100;
/** The proxy accepts a deleted user's ID token for up to ~1 h; rows younger than this wait for a later run. */
export const ANONYMISE_MIN_AGE_MS = 2 * 60 * 60_000;

export interface DailyResult {
  ok: boolean;
  detail: string;
}

@Injectable()
export class DailyJob {
  private readonly logger = new Logger(DailyJob.name);

  constructor(
    @Inject(DB) private readonly db: Database,
    @Inject(ENV) private readonly env: Env,
    @Inject(CLOCK) private readonly clock: Clock,
    @Inject(BIGQUERY) private readonly warehouse: UsageWarehouse,
    @Inject(DUMPER) private readonly dumper: Dumper,
  ) {}

  /** Keep-alive, then drain the anonymise queue, then back up. A failing step is recorded and never stops later steps or throws. */
  async run(): Promise<DailyResult> {
    const startedAt = this.clock.now();
    const url = this.databaseUrl();
    const secrets = [url, url ? urlPassword(url) : undefined];
    const parts: string[] = [];
    const failed: string[] = [];

    const step = async (name: string, fn: () => Promise<string>) => {
      try {
        parts.push(`${name}: ${await fn()}`);
      } catch (err) {
        failed.push(name);
        const msg = safeMessage(err, secrets);
        parts.push(`${name} FAILED: ${msg}`);
        this.logger.error(`Daily step ${name} failed: ${msg}`);
      }
    };

    await step('keep-alive', async () => {
      await this.db.execute(sql`SELECT 1`);
      const res = await this.db.execute(sql`SELECT count(*)::int AS n FROM emo.users`);
      return `ok (${(res.rows[0] as { n: number }).n} users)`;
    });
    await step('anonymise', () => this.drainAnonymiseQueue(startedAt, secrets));
    await step('backup', async () => {
      if (!url) throw new Error('no database URL');
      const { file, pruned } = await backup({ dumper: this.dumper, dir: this.env.BACKUP_DIR, url, appEnv: this.env.APP_ENV, now: startedAt });
      return `ok ${file.split('/').pop()} (pruned ${pruned.length})`;
    });

    const ok = failed.length === 0;
    const detail = ok ? parts.join('; ') : `failed: ${failed.join(', ')}; ${parts.join('; ')}`;
    try {
      await recordJobRun(this.db, { name: 'daily', startedAt, finishedAt: this.clock.now(), ok, detail });
    } catch (err) {
      this.logger.error(`Could not record daily run: ${safeMessage(err, secrets)}`);
    }
    return { ok, detail };
  }

  private databaseUrl(): string | undefined {
    try {
      return resolveDatabaseUrl(this.env);
    } catch {
      return undefined;
    }
  }

  /** Anonymises queued users deleted more than 2 h ago, drops their usage_rollups, and dequeues each success. */
  private async drainAnonymiseQueue(now: Date, secrets: Array<string | undefined>): Promise<string> {
    const rows = await this.db
      .select()
      .from(anonymiseQueue)
      .where(lt(anonymiseQueue.requestedAt, new Date(now.getTime() - ANONYMISE_MIN_AGE_MS)))
      .orderBy(asc(anonymiseQueue.requestedAt))
      .limit(ANONYMISE_BATCH);
    let done = 0;
    let failed = 0;
    for (const row of rows) {
      try {
        await this.warehouse.anonymiseUser(row.userId);
        await this.db.transaction(async (tx) => {
          await tx.delete(usageRollups).where(eq(usageRollups.userId, row.userId));
          await tx.delete(anonymiseQueue).where(eq(anonymiseQueue.userId, row.userId));
        });
        done++;
      } catch (err) {
        failed++;
        await this.db
          .update(anonymiseQueue)
          .set({ attempts: sql`${anonymiseQueue.attempts} + 1`, lastError: safeMessage(err, secrets) })
          .where(eq(anonymiseQueue.userId, row.userId))
          .catch((e) => this.logger.error(`Could not record anonymise failure: ${safeMessage(e, secrets)}`));
      }
    }
    return `anonymised ${done}, failed ${failed}`;
  }
}
