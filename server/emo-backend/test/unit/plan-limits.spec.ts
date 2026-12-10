import { planLimitsSchema } from '../../src/plans/plan-limits.service';

const FREE = { dailyTurns: 10, liveTurnsPerDay: 0, monthlyBudgetInr: 50, webAnswersPerDay: 0, cabinMembers: 1, savedPlaces: 2, fullMemory: false, priority: false, allTools: false };

describe('planLimitsSchema', () => {
  it('accepts the seeded FREE limits, Int.MAX_VALUE as unlimited, and a fractional budget', () => {
    expect(planLimitsSchema.parse(FREE)).toEqual(FREE);
    expect(planLimitsSchema.safeParse({ ...FREE, savedPlaces: 2147483647, monthlyBudgetInr: 12.5 }).success).toBe(true);
  });

  it.each(['dailyTurns', 'liveTurnsPerDay', 'webAnswersPerDay', 'cabinMembers', 'savedPlaces'])('%s must be a non-negative integer', (field) => {
    expect(planLimitsSchema.safeParse({ ...FREE, [field]: 1.5 }).success).toBe(false);
    expect(planLimitsSchema.safeParse({ ...FREE, [field]: -1 }).success).toBe(false);
  });

  it('monthlyBudgetInr must be non-negative', () => {
    expect(planLimitsSchema.safeParse({ ...FREE, monthlyBudgetInr: -0.01 }).success).toBe(false);
  });
});
