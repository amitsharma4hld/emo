import { pgSchema } from 'drizzle-orm/pg-core';

/** Every EMO table lives in the `emo` schema (the Supabase project is shared with nothing else, but stay explicit). */
export const emo = pgSchema('emo');
