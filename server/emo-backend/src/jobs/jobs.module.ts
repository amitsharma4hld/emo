import { DynamicModule, Module } from '@nestjs/common';
import { ScheduleModule } from '@nestjs/schedule';
import { DailyJob } from './daily.job';
import { Scheduler } from './scheduler';
import { UsageRollupJob } from './usage-rollup.job';

@Module({})
export class JobsModule {
  /** `scheduled: false` registers the jobs without any cron trigger (tests call run() directly). */
  static register(scheduled: boolean): DynamicModule {
    return {
      module: JobsModule,
      imports: scheduled ? [ScheduleModule.forRoot()] : [],
      providers: [DailyJob, UsageRollupJob, ...(scheduled ? [Scheduler] : [])],
      exports: [DailyJob, UsageRollupJob],
    };
  }
}
