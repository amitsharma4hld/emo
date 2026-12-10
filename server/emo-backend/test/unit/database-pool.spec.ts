import { loadEnv } from '../../src/config/env';
import { assertVerifiedTls } from '../../src/database/connection';
import { createPool } from '../../src/database/database.module';
import { runMigrations } from '../../src/database/migrate';

const base = { ...process.env };
const SESSION = 'postgres://u:hunter2@aws-0-x.pooler.supabase.com:5432/postgres';
const CA_B64 = Buffer.from('-----BEGIN CERTIFICATE-----\nx\n-----END CERTIFICATE-----\n').toString('base64');

describe('createPool', () => {
  it('refuses a transaction-mode pooler URL (port 6543)', () => {
    const env = loadEnv({ ...base, DATABASE_URL: 'postgres://u:p@aws-0-x.pooler.supabase.com:6543/postgres?sslmode=verify-full', DATABASE_URL_UNPOOLED: '' });
    expect(() => createPool(env)).toThrow(/transaction-mode pooler/);
  });

  it('refuses a remote host without a CA or sslmode=verify-ca|verify-full, naming the fix and not the password', () => {
    const env = loadEnv({ ...base, DATABASE_URL: SESSION, DATABASE_URL_UNPOOLED: '' });
    expect(() => createPool(env)).toThrow(/DATABASE_CA_CERT_B64/);
    expect(() => createPool(env)).not.toThrow(/hunter2/);
  });

  it('accepts a session-mode URL with a CA configured', async () => {
    const env = loadEnv({ ...base, DATABASE_URL: SESSION, DATABASE_URL_UNPOOLED: '', DATABASE_CA_CERT_B64: CA_B64 });
    await createPool(env).end();
  });

  it('accepts a session-mode URL with sslmode=verify-full', async () => {
    const env = loadEnv({ ...base, DATABASE_URL: `${SESSION}?sslmode=verify-full`, DATABASE_URL_UNPOOLED: '' });
    await createPool(env).end();
  });
});

describe('assertVerifiedTls', () => {
  it.each([
    'postgres://u:p@localhost:5434/d',
    'postgres://u:p@127.0.0.1:5432/d',
    'postgres://u:p@[::1]:5432/d',
    'postgres://u:p@host.docker.internal:5434/d',
    'postgres://u:p@postgres:5432/d',
    'postgres://u:p@db:5432/d',
  ])('lets a local or test-container host through without TLS: %s', (url) => {
    expect(() => assertVerifiedTls(url)).not.toThrow();
  });

  it.each([
    [SESSION, undefined],
    [`${SESSION}?sslmode=require`, undefined],
    [`${SESSION}?sslmode=prefer`, undefined],
    [`${SESSION}?sslmode=disable`, 'ca'],
    ['postgres://u:p@db.example.com:5432/d', 'ca'], // a CA alone does not turn TLS on for a non-Supabase host
  ])('refuses %s (CA: %s)', (url, ca) => {
    expect(() => assertVerifiedTls(url, ca)).toThrow(/verified TLS/);
  });

  it.each([
    [SESSION, 'ca'],
    [`${SESSION}?sslmode=require`, 'ca'],
    [`${SESSION}?sslmode=verify-ca`, undefined],
    [`${SESSION}?sslmode=verify-full`, undefined],
    ['postgres://u:p@db.example.com:5432/d?sslmode=require', 'ca'],
  ])('accepts %s (CA: %s)', (url, ca) => {
    expect(() => assertVerifiedTls(url, ca)).not.toThrow();
  });
});

describe('runMigrations', () => {
  it('refuses a remote host without verified TLS before connecting', async () => {
    const saved = process.env.DATABASE_CA_CERT_B64;
    delete process.env.DATABASE_CA_CERT_B64;
    try {
      await expect(runMigrations(SESSION)).rejects.toThrow(/DATABASE_CA_CERT_B64/);
    } finally {
      if (saved !== undefined) process.env.DATABASE_CA_CERT_B64 = saved;
    }
  });
});
