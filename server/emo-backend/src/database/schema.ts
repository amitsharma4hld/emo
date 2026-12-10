import { boolean, index, integer, jsonb, numeric, pgSchema, primaryKey, text, timestamp, uuid } from 'drizzle-orm/pg-core';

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

/** Every deleted user, anonymised again by the daily job once the row is 2 h old (late telemetry; BigQuery rejects UPDATE on streaming-buffer rows). */
export const anonymiseQueue = emo.table('anonymise_queue', {
  userId: text('user_id').primaryKey(), // deliberately no FK: the user row is already gone
  requestedAt: timestamp('requested_at', { withTimezone: true }).notNull().defaultNow(),
  attempts: integer('attempts').notNull().default(0),
  lastError: text('last_error'),
});

export const planEnum = emo.enum('plan', ['FREE', 'PLUS', 'PRO', 'MAX']);
export const subStateEnum = emo.enum('sub_state', ['ACTIVE', 'IN_GRACE_PERIOD', 'ON_HOLD', 'PAUSED', 'CANCELED', 'EXPIRED', 'REVOKED', 'PENDING']);

/** One row per plan; `limits` is validated by planLimitsSchema on read. Seeded by the migration. */
export const planLimits = emo.table('plan_limits', {
  plan: planEnum('plan').primaryKey(),
  limits: jsonb('limits').notNull(),
  updatedAt: timestamp('updated_at', { withTimezone: true }).notNull().defaultNow(),
  updatedBy: text('updated_by'),
});

/** Google Play subscriptions. A purchase token belongs to exactly one user. */
export const subscriptions = emo.table('subscriptions', {
  id: integer('id').primaryKey().generatedAlwaysAsIdentity(),
  userId: text('user_id')
    .notNull()
    .references(() => users.id, { onDelete: 'cascade' }),
  productId: text('product_id').notNull(),
  basePlanId: text('base_plan_id'),
  purchaseToken: text('purchase_token').notNull().unique(),
  state: subStateEnum('state').notNull(),
  expiresAt: timestamp('expires_at', { withTimezone: true }),
  autoRenewing: boolean('auto_renewing').notNull().default(false),
  linkedAt: timestamp('linked_at', { withTimezone: true }).notNull().defaultNow(),
  updatedAt: timestamp('updated_at', { withTimezone: true }).notNull().defaultNow(),
});

/** Admin-issued plan grants (comps, promotions). */
export const planGrants = emo.table('plan_grants', {
  id: integer('id').primaryKey().generatedAlwaysAsIdentity(),
  userId: text('user_id')
    .notNull()
    .references(() => users.id, { onDelete: 'cascade' }),
  plan: planEnum('plan').notNull(),
  startsAt: timestamp('starts_at', { withTimezone: true }).notNull().defaultNow(),
  expiresAt: timestamp('expires_at', { withTimezone: true }),
  reason: text('reason'),
  grantedBy: text('granted_by'),
  revokedAt: timestamp('revoked_at', { withTimezone: true }),
});

/**
 * Synced app data, last-write-wins per (user, kind, id). `updatedAt` is the phone's clock and decides conflicts;
 * `serverUpdatedAt` is the server's change sequence that pull pages by. Deletions stay as tombstones.
 */
export const syncRecords = emo.table(
  'sync_records',
  {
    userId: text('user_id')
      .notNull()
      .references(() => users.id, { onDelete: 'cascade' }),
    kind: text('kind').notNull(),
    id: uuid('id').notNull(),
    payload: jsonb('payload').notNull(),
    updatedAt: timestamp('updated_at', { withTimezone: true }).notNull(),
    deleted: boolean('deleted').notNull().default(false),
    serverUpdatedAt: timestamp('server_updated_at', { withTimezone: true }).notNull(),
  },
  (t) => [primaryKey({ columns: [t.userId, t.kind, t.id] }), index('sync_records_user_server_updated_idx').on(t.userId, t.serverUpdatedAt)],
);

/** Month-to-date usage per user copied from the warehouse by the hourly rollup; the proxy's spend ceiling reads it. `month` is Asia/Kolkata `YYYY-MM`. */
export const usageRollups = emo.table(
  'usage_rollups',
  {
    userId: text('user_id').notNull(), // no FK: usage can outlive or precede the user row
    month: text('month').notNull(),
    turns: integer('turns').notNull().default(0),
    liveTurns: integer('live_turns').notNull().default(0),
    costInr: numeric('cost_inr', { precision: 12, scale: 4, mode: 'number' }).notNull().default(0),
    updatedAt: timestamp('updated_at', { withTimezone: true }).notNull().defaultNow(),
  },
  (t) => [primaryKey({ columns: [t.userId, t.month] })],
);

/** One row per scheduled-job run (keep-alive, rollup, backup, anonymise drain). */
export const jobRuns = emo.table('job_runs', {
  id: integer('id').primaryKey().generatedAlwaysAsIdentity(),
  name: text('name').notNull(),
  startedAt: timestamp('started_at', { withTimezone: true }).notNull(),
  finishedAt: timestamp('finished_at', { withTimezone: true }),
  ok: boolean('ok').notNull(),
  detail: text('detail'),
});
