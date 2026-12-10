import { execFile } from 'node:child_process';
import { mkdir, mkdtemp, readdir, rename, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { istDate, shiftDate } from '../common/time';
import { urlPassword } from './job-runs';

export const BACKUP_RETENTION_DAYS = 14;

export interface Dumper {
  dump(url: string, file: string): Promise<void>;
}

/**
 * pg_dump arguments and extra environment for a postgres URL. The password goes only into PGPASSWORD (argv is
 * visible to every process on the host). TLS mirrors connectionOptions(): with a CA file and an `sslmode` or a
 * Supabase host, verify the chain and hostname against that CA; without one, `require` is tightened to
 * `verify-full` against the system CAs, as node-postgres does.
 */
export function pgDumpInvocation(url: string, file: string, caFile?: string): { args: string[]; env: Record<string, string> } {
  const parsed = new URL(url);
  const args = ['--schema=emo', '--format=custom', '--file', file];
  if (parsed.hostname) args.push('--host', parsed.hostname.replace(/^\[(.*)\]$/, '$1'));
  if (parsed.port) args.push('--port', parsed.port);
  if (parsed.username) args.push('--username', decodeURIComponent(parsed.username));
  const dbname = decodeURIComponent(parsed.pathname.replace(/^\//, ''));
  if (dbname) args.push('--dbname', dbname);

  const env: Record<string, string> = {};
  const password = urlPassword(url);
  if (password) env.PGPASSWORD = password;

  const sslmode = parsed.searchParams.get('sslmode');
  const isSupabaseHost = /\.supabase\.(com|co)$/.test(parsed.hostname);
  if (caFile && sslmode !== 'disable' && (sslmode || isSupabaseHost)) {
    env.PGSSLMODE = 'verify-full';
    env.PGSSLROOTCERT = caFile;
  } else if (sslmode === 'require' || sslmode === 'verify-full') {
    env.PGSSLMODE = 'verify-full';
    env.PGSSLROOTCERT = 'system';
  } else if (sslmode === 'verify-ca') {
    env.PGSSLMODE = 'verify-ca';
    env.PGSSLROOTCERT = 'system';
  } else if (sslmode) {
    env.PGSSLMODE = sslmode;
  }
  return { args, env };
}

/** Runs pg_dump without a shell. Neither the URL nor its password appears in argv, logs or errors. */
export class PgDumper implements Dumper {
  constructor(private readonly caCertPem?: string) {}

  async dump(url: string, file: string): Promise<void> {
    const caDir = this.caCertPem ? await mkdtemp(join(tmpdir(), 'emo-pgdump-ca-')) : undefined;
    try {
      const caFile = caDir ? join(caDir, 'ca.pem') : undefined;
      if (caFile) await writeFile(caFile, this.caCertPem!, { mode: 0o600 });
      const { args, env } = pgDumpInvocation(url, file, caFile);
      const secrets = [url, urlPassword(url)].filter((s): s is string => !!s);
      await new Promise<void>((resolve, reject) => {
        execFile('pg_dump', args, { timeout: 10 * 60_000, env: { ...process.env, ...env } }, (err, _stdout, stderr) => {
          if (!err) return resolve();
          let detail = String(stderr || err.message);
          for (const s of secrets) detail = detail.split(s).join('<redacted>');
          reject(new Error(`pg_dump failed: ${detail.slice(0, 500)}`));
        });
      });
    } finally {
      if (caDir) await rm(caDir, { recursive: true, force: true });
    }
  }
}

/**
 * Dumps schema emo to `<dir>/emo-<appEnv>-<YYYY-MM-DD>.dump` (Asia/Kolkata date) through a `.tmp` file that is
 * renamed only on success, so a failed run never leaves a truncated dump (or replaces the day's good one). Then
 * deletes this environment's dumps older than 14 days, also when the dump failed; a dump failure is rethrown.
 */
export async function backup(opts: { dumper: Dumper; dir: string; url: string; appEnv: string; now: Date }): Promise<{ file: string; pruned: string[] }> {
  const { dumper, dir, url, appEnv, now } = opts;
  await mkdir(dir, { recursive: true });
  const today = istDate(now);
  const file = join(dir, `emo-${appEnv}-${today}.dump`);
  const tmp = `${file}.tmp`;
  let dumpError: unknown;
  try {
    await dumper.dump(url, tmp);
    await rename(tmp, file);
  } catch (err) {
    dumpError = err;
    await rm(tmp, { force: true });
  }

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
  if (dumpError !== undefined) throw dumpError;
  return { file, pruned };
}
