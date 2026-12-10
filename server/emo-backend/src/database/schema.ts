import { pgSchema } from 'drizzle-orm/pg-core';

/**
 * Every EMO table lives in the `emo` schema. Exported so drizzle-kit owns it: the initial migration
 * contains `CREATE SCHEMA "emo"`, and migrate.ts does not pre-create it.
 */
export const emo = pgSchema('emo');
