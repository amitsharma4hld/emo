import { Inject, Injectable } from '@nestjs/common';
import { z } from 'zod';
import { CLOCK, type Clock } from '../common/tokens';
import { DB, type Database } from '../database/database.module';
import { planLimits } from '../database/schema';
import type { PlanName } from './effective-plan';

/** Unlimited is Int.MAX_VALUE (2147483647), never -1: the Android app clamps negatives to 0. */
const count = z.number().int().nonnegative();
export const planLimitsSchema = z.object({
  dailyTurns: count,
  liveTurnsPerDay: count,
  monthlyBudgetInr: z.number().nonnegative(),
  webAnswersPerDay: count,
  cabinMembers: count,
  savedPlaces: count,
  fullMemory: z.boolean(),
  priority: z.boolean(),
  allTools: z.boolean(),
});
export type PlanLimits = z.infer<typeof planLimitsSchema>;

const PLANS: PlanName[] = ['FREE', 'PLUS', 'PRO', 'MAX'];
const TTL_MS = 60_000;

@Injectable()
export class PlanLimitsService {
  private cache: { at: number; value: Record<PlanName, PlanLimits> } | null = null;

  constructor(
    @Inject(DB) private readonly db: Database,
    @Inject(CLOCK) private readonly clock: Clock,
  ) {}

  /** All plans' limits, cached for 60 s. */
  async all(): Promise<Record<PlanName, PlanLimits>> {
    const now = this.clock.now().getTime();
    if (this.cache && Math.abs(now - this.cache.at) < TTL_MS) return this.cache.value;
    const rows = await this.db.select().from(planLimits);
    const value = {} as Record<PlanName, PlanLimits>;
    for (const plan of PLANS) {
      const row = rows.find((r) => r.plan === plan);
      if (!row) throw new Error(`plan_limits has no row for ${plan}`);
      value[plan] = planLimitsSchema.parse(row.limits);
    }
    this.cache = { at: now, value };
    return value;
  }

  async forPlan(plan: PlanName): Promise<PlanLimits> {
    return (await this.all())[plan];
  }
}
