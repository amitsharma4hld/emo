import { execFile } from 'node:child_process';
import { mkdir, readdir, rm } from 'node:fs/promises';
import { join } from 'node:path';
import { istDate, shiftDate } from '../common/time';

export const BACKUP_RETENTION_DAYS = 14;

export interface Dumper {
  dump(url: string, file: string): Promise<void>;
}

/** Runs pg_dump without a shell. The URL holds the password: it is passed as an argument and never logged or put in an error. */
export class PgDumper implements Dumper {
  dump(url: string, file: string): Promise<void> {
    return new Promise((resolve, reject) => {
      execFile('pg_dump', ['--schema=emo', '--format=custom', '--file', file, url], { timeout: 10 * 60_000 }, (err, _stdout, stderr) => {
        if (!err) return resolve();
        const detail = String(stderr || err.message).split(url).join('<url>').slice(0, 500);
        reject(new Error(`pg_dump failed: ${detail}`));
      });
    });
  }
}

/** Dumps schema emo to `<dir>/emo-<appEnv>-<YYYY-MM-DD>.dump` (Asia/Kolkata date), then deletes this environment's dumps older than 14 days. */
export async function backup(opts: { dumper: Dumper; dir: string; url: string; appEnv: string; now: Date }): Promise<{ file: string; pruned: string[] }> {
  const { dumper, dir, url, appEnv, now } = opts;
  await mkdir(dir, { recursive: true });
  const today = istDate(now);
  const file = join(dir, `emo-${appEnv}-${today}.dump`);
  await dumper.dump(url, file);

  const cutoff = shiftDate(today, -BACKUP_RETENTION_DAYS);
  const pattern = new RegExp(`^emo-${appEnv}-(\\d{4}-\\d{2}-\\d{2})\\.dump$`);
  const pruned: string[] = [];
  for (const name of await readdir(dir)) {
    const date = pattern.exec(name)?.[1];
    if (date && date < cutoff) {
      await rm(join(dir, name), { force: true });
      pruned.push(name);
    }
  }
  return { file, pruned };
}
