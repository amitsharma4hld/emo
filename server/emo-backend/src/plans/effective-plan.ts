export type PlanName = 'FREE' | 'PLUS' | 'PRO' | 'MAX';
export type PlanSource = 'free' | 'play' | 'grant';
export type SubState = 'ACTIVE' | 'IN_GRACE_PERIOD' | 'ON_HOLD' | 'PAUSED' | 'CANCELED' | 'EXPIRED' | 'REVOKED' | 'PENDING';

/** A renewal notification may be late: ACTIVE and IN_GRACE_PERIOD subs keep their plan this long past expiresAt. */
export const PLAY_EXPIRY_MARGIN_MS = 24 * 60 * 60 * 1000;

const RANK: Record<PlanName, number> = { FREE: 0, PLUS: 1, PRO: 2, MAX: 3 };

const PRODUCT_PLANS: Record<string, PlanName> = { emo_plus: 'PLUS', emo_pro: 'PRO', emo_max: 'MAX' };

/** Play product id to plan; unknown products grant nothing. */
export function planForProduct(productId: string): PlanName | null {
  return PRODUCT_PLANS[productId] ?? null;
}

export interface EffectivePlanInput {
  subs: Array<{ plan: PlanName; state: SubState; expiresAt: Date | null }>;
  grants: Array<{ plan: PlanName; startsAt: Date; expiresAt: Date | null; revokedAt: Date | null }>;
  now: Date;
}

export interface EffectivePlanResult {
  plan: PlanName;
  source: PlanSource;
  expiresAt: Date | null;
}

/** The highest plan among live Play subscriptions and live grants at `now`; on a tie Play wins; otherwise FREE. */
export function effectivePlan({ subs, grants, now }: EffectivePlanInput): EffectivePlanResult {
  const t = now.getTime();
  const candidates: EffectivePlanResult[] = [];
  for (const s of subs) {
    const live =
      ((s.state === 'ACTIVE' || s.state === 'IN_GRACE_PERIOD') && (s.expiresAt === null || s.expiresAt.getTime() > t - PLAY_EXPIRY_MARGIN_MS)) ||
      (s.state === 'CANCELED' && s.expiresAt !== null && s.expiresAt.getTime() > t);
    if (live) candidates.push({ plan: s.plan, source: 'play', expiresAt: s.expiresAt });
  }
  for (const g of grants) {
    const live = g.revokedAt === null && g.startsAt.getTime() <= t && (g.expiresAt === null || g.expiresAt.getTime() > t);
    if (live) candidates.push({ plan: g.plan, source: 'grant', expiresAt: g.expiresAt });
  }
  let best: EffectivePlanResult = { plan: 'FREE', source: 'free', expiresAt: null };
  for (const c of candidates) {
    if (RANK[c.plan] > RANK[best.plan] || (RANK[c.plan] === RANK[best.plan] && c.source === 'play' && best.source === 'grant')) best = c;
  }
  return best;
}
