import { Inject, Injectable } from '@nestjs/common';
import { eq } from 'drizzle-orm';
import { CLOCK, type Clock } from '../common/tokens';
import { DB, type Database } from '../database/database.module';
import { planGrants, subscriptions } from '../database/schema';
import { effectivePlan, type PlanName, type PlanSource, planForProduct } from './effective-plan';
import { type PlanLimits, PlanLimitsService } from './plan-limits.service';

export interface EffectivePlan {
  plan: PlanName;
  planSource: PlanSource;
  planExpiresAt: string | null;
  limits: PlanLimits;
}

@Injectable()
export class EffectivePlanService {
  constructor(
    @Inject(DB) private readonly db: Database,
    @Inject(CLOCK) private readonly clock: Clock,
    private readonly limits: PlanLimitsService,
  ) {}

  async forUser(uid: string): Promise<EffectivePlan> {
    const [subRows, grants] = await Promise.all([
      this.db.select().from(subscriptions).where(eq(subscriptions.userId, uid)),
      this.db.select().from(planGrants).where(eq(planGrants.userId, uid)),
    ]);
    const subs = subRows.flatMap((s) => {
      const plan = planForProduct(s.productId);
      return plan ? [{ plan, state: s.state, expiresAt: s.expiresAt }] : [];
    });
    const result = effectivePlan({ subs, grants, now: this.clock.now() });
    return {
      plan: result.plan,
      planSource: result.source,
      planExpiresAt: result.expiresAt?.toISOString() ?? null,
      limits: await this.limits.forPlan(result.plan),
    };
  }
}
