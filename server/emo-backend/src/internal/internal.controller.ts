import { Controller, Get, Inject, UseGuards } from '@nestjs/common';
import { and, eq, gt, isNotNull } from 'drizzle-orm';
import { CLOCK, type Clock } from '../common/tokens';
import { istMonth } from '../common/time';
import { DB, type Database } from '../database/database.module';
import { planGrants, subscriptions, usageRollups, users } from '../database/schema';
import { effectivePlan, type PlanName, planForProduct } from '../plans/effective-plan';
import { type PlanLimits, PlanLimitsService } from '../plans/plan-limits.service';
import { InternalSecretGuard } from './internal-secret.guard';

export interface Denylist {
  generatedAt: string;
  banned: string[];
  plans: Record<string, PlanName>;
  spendInr: Record<string, number>;
  limits: Record<PlanName, PlanLimits>;
}

/** Polled by the Cloud Run proxy every 60 s. */
@Controller('internal')
@UseGuards(InternalSecretGuard)
export class InternalController {
  constructor(
    @Inject(DB) private readonly db: Database,
    @Inject(CLOCK) private readonly clock: Clock,
    private readonly limits: PlanLimitsService,
  ) {}

  @Get('denylist')
  async denylist(): Promise<Denylist> {
    const now = this.clock.now();
    const [bannedRows, grantRows, subRows, spendRows, limits] = await Promise.all([
      this.db.select({ id: users.id }).from(users).where(isNotNull(users.bannedAt)),
      this.db.select().from(planGrants),
      this.db.select().from(subscriptions),
      this.db
        .select({ userId: usageRollups.userId, costInr: usageRollups.costInr })
        .from(usageRollups)
        .where(and(eq(usageRollups.month, istMonth(now)), gt(usageRollups.costInr, 0))),
      this.limits.all(),
    ]);

    // Only users with a grant or a subscription row can be above FREE, so everyone else is never loaded.
    const byUser = new Map<string, { subs: Parameters<typeof effectivePlan>[0]['subs']; grants: Parameters<typeof effectivePlan>[0]['grants'] }>();
    const entry = (uid: string) => {
      let e = byUser.get(uid);
      if (!e) byUser.set(uid, (e = { subs: [], grants: [] }));
      return e;
    };
    for (const g of grantRows) entry(g.userId).grants.push(g);
    for (const s of subRows) {
      const plan = planForProduct(s.productId);
      if (plan) entry(s.userId).subs.push({ plan, state: s.state, expiresAt: s.expiresAt });
    }
    const plans: Record<string, PlanName> = {};
    for (const [uid, input] of byUser) {
      const { plan } = effectivePlan({ ...input, now });
      if (plan !== 'FREE') plans[uid] = plan;
    }

    return {
      generatedAt: now.toISOString(),
      banned: bannedRows.map((r) => r.id),
      plans,
      spendInr: Object.fromEntries(spendRows.map((r) => [r.userId, r.costInr])),
      limits,
    };
  }
}
