export type PlanName = 'FREE' | 'PLUS' | 'PRO' | 'MAX';
export type PlanSource = 'free' | 'play' | 'grant';

/** -1 means unlimited. Same shape as the app's PlanDefaults. */
export interface PlanLimits {
  dailyTurns: number;
  liveTurnsPerDay: number;
  monthlyBudgetInr: number;
  webAnswersPerDay: number;
  cabinMembers: number;
  savedPlaces: number;
  fullMemory: boolean;
  priority: boolean;
  allTools: boolean;
}

export const FREE_LIMITS: PlanLimits = {
  dailyTurns: 10,
  liveTurnsPerDay: 0,
  monthlyBudgetInr: 50,
  webAnswersPerDay: 0,
  cabinMembers: 1,
  savedPlaces: 2,
  fullMemory: false,
  priority: false,
  allTools: false,
};

export interface EffectivePlan {
  plan: PlanName;
  planSource: PlanSource;
  planExpiresAt: string | null;
  limits: PlanLimits;
}

/** The seam Task 3 replaces with the DB-backed effective plan (Play subscription / grant, plan_limits table). */
export function effectivePlanFor(_uid: string): EffectivePlan {
  return { plan: 'FREE', planSource: 'free', planExpiresAt: null, limits: FREE_LIMITS };
}
