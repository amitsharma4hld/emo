import { loadEnv } from '../../src/config/env';
import { createPool } from '../../src/database/database.module';

const base = { ...process.env };

describe('createPool', () => {
  it('refuses a transaction-mode pooler URL (port 6543)', () => {
    const env = loadEnv({ ...base, DATABASE_URL: 'postgres://u:p@aws-0-x.pooler.supabase.com:6543/postgres', DATABASE_URL_UNPOOLED: '' });
    expect(() => createPool(env)).toThrow(/transaction-mode pooler/);
  });

  it('accepts a session-mode URL', async () => {
    const env = loadEnv({ ...base, DATABASE_URL: 'postgres://u:p@aws-0-x.pooler.supabase.com:5432/postgres', DATABASE_URL_UNPOOLED: '' });
    const pool = createPool(env);
    await pool.end();
  });
});
