import { chmod, mkdtemp, readdir, readFile, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { backup, PgDumper, pgDumpInvocation } from '../../src/jobs/backup';

const NOW = new Date('2026-12-10T02:00:00Z'); // 2026-12-10 IST
const URL_ = 'postgres://emo.ref:s3cr%40t-pw@aws-0-ap-south-1.pooler.supabase.com:5432/postgres';

describe('backup()', () => {
  let dir: string;
  beforeEach(async () => {
    dir = await mkdtemp(join(tmpdir(), 'emo-backup-unit-'));
  });
  afterEach(async () => {
    await rm(dir, { recursive: true, force: true });
  });

  it('dumps into a .tmp file and renames it only when the dump succeeds', async () => {
    const seen: string[] = [];
    const dumper = {
      dump: async (_url: string, file: string) => {
        seen.push(file);
        expect(await readdir(dir)).not.toContain('emo-dev-2026-12-10.dump');
        await writeFile(file, 'complete');
      },
    };
    const { file } = await backup({ dumper, dir, url: URL_, appEnv: 'dev', now: NOW });
    expect(seen).toEqual([join(dir, 'emo-dev-2026-12-10.dump.tmp')]);
    expect(file).toBe(join(dir, 'emo-dev-2026-12-10.dump'));
    expect(await readdir(dir)).toEqual(['emo-dev-2026-12-10.dump']);
    expect(await readFile(file, 'utf8')).toBe('complete');
  });

  it('on a failed dump removes the partial file, keeps an earlier good dump of the day, still prunes, and rethrows', async () => {
    await writeFile(join(dir, 'emo-dev-2026-12-10.dump'), 'earlier good');
    await writeFile(join(dir, 'emo-dev-2026-11-25.dump'), 'old'); // 15 days
    const dumper = {
      dump: async (_url: string, file: string) => {
        await writeFile(file, 'partial');
        throw new Error('pg_dump failed: connection lost');
      },
    };
    await expect(backup({ dumper, dir, url: URL_, appEnv: 'dev', now: NOW })).rejects.toThrow('connection lost');
    expect((await readdir(dir)).sort()).toEqual(['emo-dev-2026-12-10.dump']);
    expect(await readFile(join(dir, 'emo-dev-2026-12-10.dump'), 'utf8')).toBe('earlier good');
  });
});

describe('pgDumpInvocation', () => {
  it('passes connection parts as arguments and the password only through PGPASSWORD', () => {
    const { args, env } = pgDumpInvocation('postgres://emo:emo_test@localhost:5434/emo_test', '/tmp/x.dump');
    expect(args).toEqual(['--schema=emo', '--format=custom', '--file', '/tmp/x.dump', '--host', 'localhost', '--port', '5434', '--username', 'emo', '--dbname', 'emo_test']);
    expect(env).toEqual({ PGPASSWORD: 'emo_test' });
  });

  it('decodes a percent-encoded user and password and never puts them in argv', () => {
    const { args, env } = pgDumpInvocation(URL_, '/tmp/x.dump');
    expect(args.join(' ')).not.toContain('s3cr');
    expect(args).toContain('emo.ref');
    expect(env.PGPASSWORD).toBe('s3cr@t-pw');
  });

  it('maps sslmode like the API pool: require becomes verify-full against the system CAs without a CA file', () => {
    expect(pgDumpInvocation(`${URL_}?sslmode=require`, 'f').env).toMatchObject({ PGSSLMODE: 'verify-full', PGSSLROOTCERT: 'system' });
    expect(pgDumpInvocation(`${URL_}?sslmode=verify-ca`, 'f').env).toMatchObject({ PGSSLMODE: 'verify-ca', PGSSLROOTCERT: 'system' });
    expect(pgDumpInvocation('postgres://u:p@localhost:5434/d?sslmode=disable', 'f').env).toEqual({ PGPASSWORD: 'p', PGSSLMODE: 'disable' });
  });

  it('with a CA file verifies the full chain and hostname for a Supabase host or an explicit sslmode', () => {
    expect(pgDumpInvocation(URL_, 'f', '/run/ca.pem').env).toMatchObject({ PGSSLMODE: 'verify-full', PGSSLROOTCERT: '/run/ca.pem' });
    expect(pgDumpInvocation('postgres://u:p@db.example.com:5432/d?sslmode=require', 'f', '/run/ca.pem').env).toMatchObject({ PGSSLMODE: 'verify-full', PGSSLROOTCERT: '/run/ca.pem' });
    expect(pgDumpInvocation('postgres://u:p@localhost:5434/d', 'f', '/run/ca.pem').env).toEqual({ PGPASSWORD: 'p' });
  });
});

describe('PgDumper', () => {
  let bin: string;
  let oldPath: string | undefined;
  beforeEach(async () => {
    bin = await mkdtemp(join(tmpdir(), 'emo-fake-pgdump-'));
    oldPath = process.env.PATH;
    // A stand-in pg_dump: records its argv and the TLS/password env it was given.
    await writeFile(
      join(bin, 'pg_dump'),
      `#!/bin/sh\nprintf '%s\\n' "$@" > "${bin}/argv"\nprintf 'pw=%s mode=%s root=%s\\n' "$PGPASSWORD" "$PGSSLMODE" "$PGSSLROOTCERT" > "${bin}/env"\n[ -n "$PGSSLROOTCERT" ] && [ -f "$PGSSLROOTCERT" ] && stat -c %a "$PGSSLROOTCERT" 2>/dev/null > "${bin}/mode" || stat -f %Lp "$PGSSLROOTCERT" > "${bin}/mode" 2>/dev/null\n[ -n "$FAIL" ] && { echo "boom for ${URL_} pw s3cr@t-pw" >&2; exit 1; }\nexit 0\n`,
    );
    await chmod(join(bin, 'pg_dump'), 0o755);
    process.env.PATH = `${bin}:${oldPath}`;
  });
  afterEach(async () => {
    process.env.PATH = oldPath;
    delete process.env.FAIL;
    await rm(bin, { recursive: true, force: true });
  });

  it('runs pg_dump without the password in argv, with a 0600 CA file that is removed afterwards', async () => {
    await new PgDumper('-----BEGIN CERTIFICATE-----\nx\n-----END CERTIFICATE-----\n').dump(URL_, join(bin, 'out.dump'));
    const argv = await readFile(join(bin, 'argv'), 'utf8');
    expect(argv).not.toContain('s3cr');
    expect(argv).not.toContain('postgres://');
    const env = await readFile(join(bin, 'env'), 'utf8');
    expect(env).toMatch(/^pw=s3cr@t-pw mode=verify-full root=\/.+\n$/);
    expect((await readFile(join(bin, 'mode'), 'utf8')).trim()).toBe('600');
    const caPath = /root=(\S+)/.exec(env)![1]!;
    await expect(readFile(caPath)).rejects.toThrow();
  });

  it('redacts the URL and the password from a failure', async () => {
    process.env.FAIL = '1';
    const err: Error = await new PgDumper().dump(URL_, join(bin, 'out.dump')).then(
      () => new Error('expected a failure'),
      (e: Error) => e,
    );
    expect(err.message).toMatch(/^pg_dump failed: /);
    expect(err.message).not.toContain('s3cr');
    expect(err.message).not.toContain('postgres://');
  });
});
