import { Injectable } from '@nestjs/common';
import { Cron } from '@nestjs/schedule';
import { DailyJob } from './daily.job';
import { UsageRollupJob } from './usage-rollup.job';

/** Cron triggers only; registered only when scheduling is on (never in tests or the one-shot run-daily entry). */
@Injectable()
export class Scheduler {
  constructor(
    private readonly daily: DailyJob,
    private readonly rollup: UsageRollupJob,
  ) {}

  @Cron('0 3 * * *', { name: 'emo-daily', timeZone: 'Asia/Kolkata' })
  runDaily(): Promise<unknown> {
    return this.daily.run();
  }

  @Cron('0 * * * *', { name: 'emo-usage-rollup' })
  runRollup(): Promise<void> {
    return this.rollup.run();
  }
}
