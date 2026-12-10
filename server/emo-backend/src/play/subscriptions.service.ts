import { Inject, Injectable, Logger } from '@nestjs/common';
import { and, eq, sql } from 'drizzle-orm';
import { AppError, Errors } from '../common/errors';
import { PLAY_CLIENT } from '../common/tokens';
import { DB, type Database } from '../database/database.module';
import { subscriptions } from '../database/schema';
import { planForProduct } from '../plans/effective-plan';
import { type MeResponse, UsersService } from '../users/users.service';
import { InvalidPurchaseError, type PlayClient, type PlaySubscription } from './play-client';

@Injectable()
export class SubscriptionsService {
  private readonly logger = new Logger(SubscriptionsService.name);

  constructor(
    @Inject(DB) private readonly db: Database,
    @Inject(PLAY_CLIENT) private readonly play: PlayClient,
    private readonly users: UsersService,
  ) {}

  /** Checks the purchase with Play, stores it for this user, acknowledges it once, and returns the refreshed account. */
  async verify(uid: string, purchaseToken: string): Promise<MeResponse> {
    await this.users.me(uid); // 404 ACCOUNT_NOT_FOUND / 403 ACCOUNT_SUSPENDED before any Play call
    let sub: PlaySubscription;
    try {
      sub = await this.play.getSubscription(purchaseToken);
    } catch (err) {
      if (err instanceof InvalidPurchaseError) throw invalidPurchase();
      throw err;
    }
    if (!planForProduct(sub.productId)) {
      throw new AppError(400, 'UNKNOWN_PRODUCT', 'This purchase is not an EMO subscription.');
    }

    const values = {
      productId: sub.productId,
      basePlanId: sub.basePlanId,
      state: sub.state,
      expiresAt: sub.expiresAt,
      autoRenewing: sub.autoRenewing,
    };
    const [inserted] = await this.db
      .insert(subscriptions)
      .values({ userId: uid, purchaseToken, ...values })
      .onConflictDoNothing({ target: subscriptions.purchaseToken })
      .returning({ id: subscriptions.id });
    if (!inserted) {
      const [existing] = await this.db.select().from(subscriptions).where(eq(subscriptions.purchaseToken, purchaseToken));
      if (!existing) throw new Error('subscription row vanished during verify');
      if (existing.userId !== uid) {
        throw Errors.conflict('PURCHASE_OWNED_BY_ANOTHER_ACCOUNT', 'This purchase is already linked to another account.');
      }
      await this.db.update(subscriptions).set({ ...values, updatedAt: sql`now()` }).where(eq(subscriptions.id, existing.id));
    }

    if (sub.linkedPurchaseToken) {
      // An upgrade/downgrade replaces the earlier purchase: the old token stops counting right away.
      await this.db
        .update(subscriptions)
        .set({ state: 'EXPIRED', updatedAt: sql`now()` })
        .where(and(eq(subscriptions.purchaseToken, sub.linkedPurchaseToken), eq(subscriptions.userId, uid)));
    }

    await this.acknowledgeIfNeeded(sub, purchaseToken, `a purchase of ${uid}`);
    return this.users.me(uid);
  }

  /** Brings a stored purchase in line with Play after a notification. Unknown tokens are ignored: the app verifies first. */
  async refresh(purchaseToken: string, opts: { voided: boolean }): Promise<void> {
    const [row] = await this.db.select().from(subscriptions).where(eq(subscriptions.purchaseToken, purchaseToken));
    if (!row) return;
    let sub: PlaySubscription;
    try {
      sub = await this.play.getSubscription(purchaseToken);
    } catch (err) {
      if (err instanceof InvalidPurchaseError) {
        if (opts.voided) {
          await this.db.update(subscriptions).set({ state: 'REVOKED', updatedAt: sql`now()` }).where(eq(subscriptions.id, row.id));
        } else {
          this.logger.warn(`Play no longer knows a stored purchase (row ${row.id}); leaving it as is.`);
        }
        return;
      }
      throw err; // Play outage: a 5xx makes Pub/Sub redeliver
    }
    await this.db
      .update(subscriptions)
      .set({
        productId: sub.productId,
        basePlanId: sub.basePlanId,
        // A refund can still read ACTIVE for a while; a voided purchase is revoked regardless.
        state: opts.voided ? 'REVOKED' : sub.state,
        expiresAt: sub.expiresAt,
        autoRenewing: sub.autoRenewing,
        updatedAt: sql`now()`,
      })
      .where(eq(subscriptions.id, row.id));
    if (!opts.voided) await this.acknowledgeIfNeeded(sub, purchaseToken, `subscription row ${row.id}`);
  }

  /**
   * Acknowledges a live purchase Play still reports as unacknowledged. Play refunds a purchase that stays
   * unacknowledged for 3 days, so verify and every notification try again; a failure is logged, never fatal.
   */
  private async acknowledgeIfNeeded(sub: PlaySubscription, purchaseToken: string, label: string): Promise<void> {
    if (sub.acknowledged || (sub.state !== 'ACTIVE' && sub.state !== 'IN_GRACE_PERIOD')) return;
    try {
      await this.play.acknowledge(sub.productId, purchaseToken);
    } catch (err) {
      this.logger.warn(`Acknowledge failed for ${label}: ${(err as Error).message}`);
    }
  }
}

const invalidPurchase = () => new AppError(400, 'INVALID_PURCHASE', 'Google Play does not recognise this purchase.');
