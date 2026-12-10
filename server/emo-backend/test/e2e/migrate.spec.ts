import { Pool } from 'pg';
import { runMigrations } from '../../src/database/migrate';

describe('migrations own schema emo', () => {
  it('create the schema from scratch and are a no-op the second time', async () => {
    const url = process.env.DATABASE_URL!;
    const pool = new Pool({ connectionString: url });
    try {
      await pool.query('DROP SCHEMA IF EXISTS emo CASCADE');
      await pool.query('DROP SCHEMA IF EXISTS drizzle CASCADE');
      await runMigrations(url);
      await runMigrations(url);
      const r = await pool.query("select 1 from information_schema.schemata where schema_name = 'emo'");
      expect(r.rowCount).toBe(1);
    } finally {
      await pool.end();
    }
  });
});
