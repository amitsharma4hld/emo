import { Inject, Injectable, Logger } from '@nestjs/common';
import { sql } from 'drizzle-orm';
import type { UsageWarehouse } from '../bigquery/bigquery';
import { BIGQUERY, CLOCK, type Clock } from '../common/tokens';
import { DB, type Database } from '../database/database.module';
import { usageRollups } from '../database/schema';
import { recordJobRun, safeMessage } from './job-runs';

@Injectable()
export class UsageRollupJob {
  private readonly logger = new Logger(UsageRollupJob.name);

  constructor(
    @Inject(DB) private readonly db: Database,
    @Inject(CLOCK) private readonly clock: Clock,
    @Inject(BIGQUERY) private readonly warehouse: UsageWarehouse,
  ) {}

  /** Copies the warehouse's month-to-date usage into usage_rollups. Never throws: a failure is logged and recorded in job_runs. */
  async run(): Promise<void> {
    const startedAt = this.clock.now();
    let ok = true;
    let detail: string;
    try {
      const rows = await this.warehouse.monthToDate();
      for (let i = 0; i < rows.length; i += 500) {
        await this.db
          .insert(usageRollups)
          .values(rows.slice(i, i + 500).map((r) => ({ userId: r.uid, month: r.month, turns: r.turns, liveTurns: r.liveTurns, costInr: r.costInr, updatedAt: startedAt })))
          .onConflictDoUpdate({
            target: [usageRollups.userId, usageRollups.month],
            set: { turns: sql`excluded.turns`, liveTurns: sql`excluded.live_turns`, costInr: sql`excluded.cost_inr`, updatedAt: sql`excluded.updated_at` },
          });
      }
      detail = `upserted ${rows.length} rows`;
    } catch (err) {
      ok = false;
      detail = safeMessage(err, []);
      this.logger.error(`Usage rollup failed: ${detail}`);
    }
    try {
      await recordJobRun(this.db, { name: 'usage-rollup', startedAt, finishedAt: this.clock.now(), ok, detail });
    } catch (err) {
      this.logger.error(`Could not record usage-rollup run: ${safeMessage(err, [])}`);
    }
  }
}
