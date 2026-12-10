import { drizzle } from 'drizzle-orm/node-postgres';
import { migrate } from 'drizzle-orm/node-postgres/migrator';
import { Pool } from 'pg';
import path from 'node:path';
import { assertVerifiedTls, connectionOptions, decodeCaCert, isPooledUrl, resolveDatabaseUrl } from './connection';

/**
 * Applies pending SQL migrations from ./drizzle (the initial one creates schema `emo`).
 * Run as a release step (`npm run db:migrate`), never on app boot. Needs a direct or session-mode
 * connection: a transaction-mode pooler (port 6543) can fail a migration half-way.
 */
export async function runMigrations(databaseUrl: string): Promise<void> {
  if (isPooledUrl(databaseUrl)) {
    throw new Error('Migrations need a direct or session-mode connection (not port 6543): set DATABASE_URL_UNPOOLED');
  }
  const ca = decodeCaCert(process.env.DATABASE_CA_CERT_B64);
  assertVerifiedTls(databaseUrl, ca);
  const pool = new Pool({ ...connectionOptions(databaseUrl, ca), max: 1, connectionTimeoutMillis: 15_000 });
  try {
    await migrate(drizzle(pool), { migrationsFolder: path.resolve(__dirname, '../../drizzle') });
  } finally {
    await pool.end();
  }
}

if (require.main === module) {
  let url: string;
  try {
    url = resolveDatabaseUrl(process.env);
  } catch (err) {
    console.error((err as Error).message);
    process.exit(1);
  }
  runMigrations(url)
    .then(() => console.log('Migrations applied'))
    .catch((err) => {
      console.error(err);
      process.exit(1);
    });
}
