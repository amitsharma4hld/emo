import type { Database } from '../database/database.module';
import { jobRuns } from '../database/schema';

export async function recordJobRun(db: Database, run: { name: string; startedAt: Date; finishedAt: Date; ok: boolean; detail: string }): Promise<void> {
  await db.insert(jobRuns).values(run);
}

/** Error text safe to log or store: never contains the database URL or its password. */
export function safeMessage(err: unknown, secrets: Array<string | undefined>, max = 300): string {
  let msg = err instanceof Error ? err.message : String(err);
  for (const s of secrets) {
    if (s) msg = msg.split(s).join('<redacted>');
  }
  return msg.slice(0, max);
}

/** The password inside a postgres URL, if any. */
export function urlPassword(url: string): string | undefined {
  try {
    return new URL(url).password ? decodeURIComponent(new URL(url).password) : undefined;
  } catch {
    return undefined;
  }
}
