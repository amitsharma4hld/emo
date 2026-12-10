import { integer, pgSchema, text, timestamp } from 'drizzle-orm/pg-core';

/**
 * Every EMO table lives in the `emo` schema. Exported so drizzle-kit owns it: the initial migration
 * contains `CREATE SCHEMA "emo"`, and migrate.ts does not pre-create it.
 */
export const emo = pgSchema('emo');

export const addressFormEnum = emo.enum('address_form', ['masculine', 'feminine', 'neutral']);
export const languageEnum = emo.enum('language', ['hindi', 'hinglish', 'english']);

/** One row per Firebase account; `id` is the Firebase uid. Region is state and city text only, never coordinates. */
export const users = emo.table('users', {
  id: text('id').primaryKey(),
  email: text('email'),
  displayName: text('display_name'),
  preferredName: text('preferred_name'),
  addressForm: addressFormEnum('address_form').notNull().default('neutral'),
  language: languageEnum('language'),
  state: text('state'),
  city: text('city'),
  regionUpdatedAt: timestamp('region_updated_at', { withTimezone: true }),
  bannedAt: timestamp('banned_at', { withTimezone: true }),
  banReason: text('ban_reason'),
  createdAt: timestamp('created_at', { withTimezone: true }).notNull().defaultNow(),
  lastSeenAt: timestamp('last_seen_at', { withTimezone: true }).notNull().defaultNow(),
});

/** FCM registrations. A token belongs to exactly one user: the last one to register it. */
export const devices = emo.table('devices', {
  id: integer('id').primaryKey().generatedAlwaysAsIdentity(),
  userId: text('user_id')
    .notNull()
    .references(() => users.id, { onDelete: 'cascade' }),
  fcmToken: text('fcm_token').notNull().unique(),
  appVersion: text('app_version'),
  lastSeenAt: timestamp('last_seen_at', { withTimezone: true }).notNull().defaultNow(),
});

/** Users whose telemetry could not be anonymised at deletion time (BigQuery rejects UPDATE on streaming-buffer rows). A daily job drains it. */
export const anonymiseQueue = emo.table('anonymise_queue', {
  userId: text('user_id').primaryKey(), // deliberately no FK: the user row is already gone
  requestedAt: timestamp('requested_at', { withTimezone: true }).notNull().defaultNow(),
  attempts: integer('attempts').notNull().default(0),
  lastError: text('last_error'),
});
