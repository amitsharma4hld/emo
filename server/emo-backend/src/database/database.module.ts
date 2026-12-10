import { Global, Inject, Logger, Module, OnApplicationShutdown } from '@nestjs/common';
import { drizzle, type NodePgDatabase } from 'drizzle-orm/node-postgres';
import { Pool } from 'pg';
import { ENV, type Env } from '../config/env';
import { assertVerifiedTls, connectionOptions, decodeCaCert, isPooledUrl, resolveDatabaseUrl } from './connection';
import * as schema from './schema';

export type Database = NodePgDatabase<typeof schema>;
export const DB = Symbol('DB');
export const PG_POOL = Symbol('PG_POOL');

const STATEMENT_TIMEOUT_MS = 10_000;

export function createPool(env: Env): Pool {
  const logger = new Logger('Database');
  const url = resolveDatabaseUrl(env);
  if (isPooledUrl(url)) {
    throw new Error('DATABASE_URL points at a transaction-mode pooler (port 6543); use the session-mode URL (port 5432)');
  }
  const ca = decodeCaCert(env.DATABASE_CA_CERT_B64);
  assertVerifiedTls(url, ca);
  const pool = new Pool({
    ...connectionOptions(url, ca),
    max: env.DATABASE_POOL_MAX,
    connectionTimeoutMillis: 10_000,
    idleTimeoutMillis: 30_000,
    keepAlive: true,
    statement_timeout: STATEMENT_TIMEOUT_MS,
  });
  // A dropped idle client must not crash the process; the pool opens a new one on the next query.
  pool.on('error', (err) => logger.warn(`Idle database connection closed: ${err.message}`));
  return pool;
}

@Global()
@Module({
  providers: [
    { provide: PG_POOL, inject: [ENV], useFactory: createPool },
    { provide: DB, inject: [PG_POOL], useFactory: (pool: Pool): Database => drizzle(pool, { schema }) },
  ],
  exports: [DB, PG_POOL],
})
export class DatabaseModule implements OnApplicationShutdown {
  constructor(@Inject(PG_POOL) private readonly pool: Pool) {}

  async onApplicationShutdown(): Promise<void> {
    // Already ended (tests close the pool to simulate an outage).
    if (!this.pool.ended) await this.pool.end();
  }
}
