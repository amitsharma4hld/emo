import type { PoolConfig } from 'pg';

/**
 * Connection settings shared by the API and the migration runner.
 *
 * Works with any Postgres (local Docker, the Oracle VM container) and with Supabase. Supabase
 * offers these endpoints for the same database:
 *   direct               db.<ref>.supabase.co:5432               IPv6 only (IPv4 needs a paid add-on)
 *   pooler, session      aws-0-<region>.pooler.supabase.com:5432  IPv4, behaves like a normal connection
 *   pooler, transaction  aws-0-<region>.pooler.supabase.com:6543  IPv4, Supavisor in transaction mode
 *
 * This API is a long-running server with its own `pg` pool, so it should use a direct or
 * session-mode URL. Transaction mode (port 6543) drops session features (startup parameters such
 * as statement_timeout, SET, advisory locks, prepared statements). Migrations must never use it.
 *
 * DATABASE_URL_UNPOOLED, when set, wins over DATABASE_URL: put the direct/session URL there and
 * keep DATABASE_URL for a transaction-mode URL if you ever need one.
 */
export interface DatabaseUrls {
  DATABASE_URL?: string;
  DATABASE_URL_UNPOOLED?: string;
}

export function resolveDatabaseUrl(env: DatabaseUrls): string {
  const url = env.DATABASE_URL_UNPOOLED || env.DATABASE_URL;
  if (!url) throw new Error('DATABASE_URL is not set');
  return url;
}

/** True for transaction-mode poolers (port 6543), which reject session-level settings. */
export function isPooledUrl(url: string): boolean {
  return new URL(url).port === '6543';
}

/**
 * Turns a libpq-style URL into node-postgres options.
 *
 * - Without a CA: `sslmode=require` is already treated as `verify-full` by node-postgres
 *   (certificate and hostname checked) but logs a deprecation warning on every connect; it is
 *   written as `verify-full` so the behaviour is explicit and the logs stay clean.
 * - With a CA (`caCertPem`): Supabase's certificates are signed by its own CA, which Node does not
 *   trust. TLS is configured explicitly (also for Supabase hosts whose copy-paste URLs carry no
 *   `sslmode`), still verifying the certificate chain and hostname. A URL with no `sslmode` and a
 *   non-Supabase host (local Docker) stays plain, so one shared CA setting never forces TLS locally.
 * - `channel_binding` is ignored by node-postgres unless `enableChannelBinding` is set, so it is
 *   mapped if a provider's URL carries it.
 */
export function connectionOptions(
  url: string,
  caCertPem?: string,
): Pick<PoolConfig, 'connectionString' | 'enableChannelBinding' | 'ssl'> {
  const parsed = new URL(url);
  const channelBinding = parsed.searchParams.get('channel_binding');
  parsed.searchParams.delete('channel_binding');

  const sslmode = parsed.searchParams.get('sslmode');
  const isSupabaseHost = /\.supabase\.(com|co)$/.test(parsed.hostname);
  if (caCertPem && sslmode !== 'disable' && (sslmode || isSupabaseHost)) {
    parsed.searchParams.delete('sslmode');
    return {
      connectionString: parsed.toString(),
      enableChannelBinding: channelBinding === 'require',
      ssl: { ca: caCertPem, rejectUnauthorized: true },
    };
  }
  if (sslmode === 'require') parsed.searchParams.set('sslmode', 'verify-full');
  return { connectionString: parsed.toString(), enableChannelBinding: channelBinding === 'require' };
}

/** Hosts that may be reached without TLS: this machine, Docker's host alias, and test/compose containers. */
const LOCAL_HOSTS = new Set(['localhost', '127.0.0.1', '::1', '[::1]', 'host.docker.internal', 'postgres', 'db']);

/**
 * Refuses a non-local database unless the connection will verify TLS: a CA is configured and connectionOptions()
 * applies it, or the URL says `sslmode=verify-ca|verify-full`. Otherwise a Supabase URL without `sslmode` (as the
 * dashboard hands it out) would silently connect in plain text. The error names the host only, never the URL.
 */
export function assertVerifiedTls(url: string, caCertPem?: string): void {
  const parsed = new URL(url);
  if (LOCAL_HOSTS.has(parsed.hostname)) return;
  const sslmode = parsed.searchParams.get('sslmode');
  const isSupabaseHost = /\.supabase\.(com|co)$/.test(parsed.hostname);
  const caApplies = !!caCertPem && sslmode !== 'disable' && (!!sslmode || isSupabaseHost);
  if (caApplies || sslmode === 'verify-ca' || sslmode === 'verify-full') return;
  throw new Error(
    `Refusing to connect to ${parsed.hostname} without verified TLS: set DATABASE_CA_CERT_B64 to the base64 of the ` +
      `database's CA certificate (Supabase: Project Settings > Database > SSL Configuration), or add ` +
      `sslmode=verify-full to the URL.`,
  );
}

/** Decodes the optional base64 PEM of the database's CA certificate. */
export function decodeCaCert(b64?: string): string | undefined {
  return b64 ? Buffer.from(b64, 'base64').toString('utf8') : undefined;
}
