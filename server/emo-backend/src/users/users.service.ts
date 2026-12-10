import { Inject, Injectable, Logger } from '@nestjs/common';
import { eq, sql } from 'drizzle-orm';
import type { VerifiedIdentity } from '../auth/firebase-verifier';
import type { FirebaseAdmin } from '../auth/firebase-verifier';
import type { UsageWarehouse } from '../bigquery/bigquery';
import { Errors } from '../common/errors';
import { BIGQUERY, FIREBASE_ADMIN } from '../common/tokens';
import { DB, type Database } from '../database/database.module';
import { anonymiseQueue, devices, users } from '../database/schema';
import type { PlanName, PlanSource } from '../plans/effective-plan';
import { EffectivePlanService } from '../plans/effective-plan.service';
import type { PlanLimits } from '../plans/plan-limits.service';

type UserRow = typeof users.$inferSelect;

export interface MeResponse {
  user: {
    uid: string;
    email: string | null;
    displayName: string | null;
    preferredName: string | null;
    addressForm: UserRow['addressForm'];
    language: UserRow['language'];
    state: string | null;
    city: string | null;
  };
  plan: PlanName;
  planSource: PlanSource;
  planExpiresAt: string | null;
  limits: PlanLimits;
  banned: false;
}

export interface ProfilePatch {
  preferredName?: string | null;
  addressForm?: UserRow['addressForm'];
  language?: UserRow['language'];
}

@Injectable()
export class UsersService {
  private readonly logger = new Logger(UsersService.name);

  constructor(
    @Inject(DB) private readonly db: Database,
    @Inject(BIGQUERY) private readonly warehouse: UsageWarehouse,
    @Inject(FIREBASE_ADMIN) private readonly firebase: FirebaseAdmin,
    private readonly plans: EffectivePlanService,
  ) {}

  /** Sign-in: creates the account on first call, refreshes last_seen_at after. The only route that creates a user. */
  async signIn(identity: VerifiedIdentity): Promise<MeResponse> {
    await this.db
      .insert(users)
      .values({ id: identity.uid, email: identity.email, displayName: identity.name })
      .onConflictDoNothing({ target: users.id });
    const [row] = await this.db
      .update(users)
      .set({
        lastSeenAt: sql`now()`,
        email: sql`coalesce(${identity.email}, ${users.email})`,
        displayName: sql`coalesce(${identity.name}, ${users.displayName})`,
      })
      .where(eq(users.id, identity.uid))
      .returning();
    if (!row) throw Errors.notFound('ACCOUNT_NOT_FOUND', 'No account for this sign-in.');
    this.assertNotBanned(row);
    return this.toMe(row);
  }

  /** The caller's current account state; same 404/403 rules as every /v1/me route. */
  async me(uid: string): Promise<MeResponse> {
    return this.toMe(await this.requireActive(uid));
  }

  async profile(uid: string, patch: ProfilePatch): Promise<MeResponse> {
    await this.requireActive(uid);
    const set: Partial<typeof users.$inferInsert> = {};
    if (patch.preferredName !== undefined) set.preferredName = patch.preferredName;
    if (patch.addressForm !== undefined) set.addressForm = patch.addressForm;
    if (patch.language !== undefined) set.language = patch.language;
    const [row] =
      Object.keys(set).length > 0
        ? await this.db.update(users).set(set).where(eq(users.id, uid)).returning()
        : await this.db.select().from(users).where(eq(users.id, uid));
    if (!row) throw accountNotFound();
    return this.toMe(row);
  }

  async setRegion(uid: string, region: { state: string; city: string }): Promise<void> {
    await this.requireActive(uid);
    await this.db.update(users).set({ state: region.state, city: region.city, regionUpdatedAt: sql`now()` }).where(eq(users.id, uid));
  }

  async registerDevice(uid: string, device: { fcmToken: string; appVersion: string }): Promise<void> {
    await this.requireActive(uid);
    await this.db
      .insert(devices)
      .values({ userId: uid, fcmToken: device.fcmToken, appVersion: device.appVersion })
      .onConflictDoUpdate({
        target: devices.fcmToken,
        set: { userId: uid, appVersion: device.appVersion, lastSeenAt: sql`now()` },
      });
  }

  /** Deletes the account. Allowed for banned users. Deletion never waits on BigQuery: a failed anonymisation is queued for a later job. */
  async deleteAccount(uid: string): Promise<void> {
    await this.requireAccount(uid);
    await this.anonymiseOrQueue(uid);
    await this.db.delete(users).where(eq(users.id, uid)); // devices cascade
    try {
      await this.firebase.deleteUser(uid);
    } catch (err) {
      // The data is already gone; a leftover sign-in identity just starts a fresh account next time.
      this.logger.warn(`Firebase deleteUser failed for ${uid}: ${(err as Error).message}`);
    }
  }

  private async anonymiseOrQueue(uid: string): Promise<void> {
    await this.db.insert(anonymiseQueue).values({ userId: uid }).onConflictDoNothing();
    try {
      await this.warehouse.anonymiseUser(uid);
      await this.db.delete(anonymiseQueue).where(eq(anonymiseQueue.userId, uid));
    } catch (err) {
      const message = (err as Error).message ?? String(err);
      this.logger.warn(`Anonymise queued for ${uid}: ${message.slice(0, 200)}`);
      await this.db
        .update(anonymiseQueue)
        .set({ attempts: sql`${anonymiseQueue.attempts} + 1`, lastError: message.slice(0, 500) })
        .where(eq(anonymiseQueue.userId, uid));
    }
  }

  private async requireAccount(uid: string): Promise<UserRow> {
    const [row] = await this.db.select().from(users).where(eq(users.id, uid));
    if (!row) throw accountNotFound();
    return row;
  }

  private async requireActive(uid: string): Promise<UserRow> {
    const row = await this.requireAccount(uid);
    this.assertNotBanned(row);
    return row;
  }

  private assertNotBanned(row: UserRow): void {
    if (row.bannedAt) throw Errors.forbidden('ACCOUNT_SUSPENDED', 'This account has been suspended.');
  }

  private async toMe(row: UserRow): Promise<MeResponse> {
    return {
      user: {
        uid: row.id,
        email: row.email,
        displayName: row.displayName,
        preferredName: row.preferredName,
        addressForm: row.addressForm,
        language: row.language,
        state: row.state,
        city: row.city,
      },
      ...(await this.plans.forUser(row.id)),
      banned: false,
    };
  }
}

const accountNotFound = () => Errors.notFound('ACCOUNT_NOT_FOUND', 'No account for this sign-in. Sign in again.');
