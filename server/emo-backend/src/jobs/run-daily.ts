import 'reflect-metadata';
import { NestFactory } from '@nestjs/core';
import { AppModule } from '../app.module';
import { DailyJob } from './daily.job';

/** One-shot entry (`node dist/jobs/run-daily.js`): runs the daily job once without HTTP or cron, exits non-zero if any step failed. */
async function main(): Promise<number> {
  const app = await NestFactory.createApplicationContext(AppModule.register({}, { scheduled: false }), { logger: ['error', 'warn', 'log'] });
  try {
    const result = await app.get(DailyJob).run();
    console.log(`daily job ${result.ok ? 'ok' : 'FAILED'}: ${result.detail}`);
    return result.ok ? 0 : 1;
  } finally {
    await app.close();
  }
}

main().then(
  (code) => process.exit(code),
  (err) => {
    console.error(err instanceof Error ? err.message : err);
    process.exit(1);
  },
);
