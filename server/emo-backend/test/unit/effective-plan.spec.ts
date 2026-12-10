import { effectivePlan, type SubState } from '../../src/plans/effective-plan';

const now = new Date('2026-12-10T12:00:00Z');
const day = 24 * 60 * 60 * 1000;
const sub = (plan: 'PLUS' | 'PRO' | 'MAX', state: SubState, expiresAt: Date | null = new Date(now.getTime() + 20 * day)) => ({ plan, state, expiresAt });
const grant = (plan: 'PLUS' | 'PRO' | 'MAX', over: Partial<{ startsAt: Date; expiresAt: Date | null; revokedAt: Date | null }> = {}) => ({
  plan,
  startsAt: new Date(now.getTime() - 5 * day),
  expiresAt: new Date(now.getTime() + 5 * day),
  revokedAt: null,
  ...over,
});

describe('effectivePlan', () => {
  it('is FREE with nothing', () => {
    expect(effectivePlan({ subs: [], grants: [], now })).toEqual({ plan: 'FREE', source: 'free', expiresAt: null });
  });

  it('gives an ACTIVE sub its plan from play', () => {
    const s = sub('PRO', 'ACTIVE');
    expect(effectivePlan({ subs: [s], grants: [], now })).toEqual({ plan: 'PRO', source: 'play', expiresAt: s.expiresAt });
  });

  it('lets a higher grant beat a lower sub', () => {
    const g = grant('PRO');
    expect(effectivePlan({ subs: [sub('PLUS', 'ACTIVE')], grants: [g], now })).toEqual({ plan: 'PRO', source: 'grant', expiresAt: g.expiresAt });
  });

  it('falls back to the sub once the higher grant expired yesterday', () => {
    const s = sub('PLUS', 'ACTIVE');
    const expired = grant('PRO', { expiresAt: new Date(now.getTime() - day) });
    expect(effectivePlan({ subs: [s], grants: [expired], now })).toEqual({ plan: 'PLUS', source: 'play', expiresAt: s.expiresAt });
  });

  it('keeps a CANCELED sub until it expires, then drops it', () => {
    expect(effectivePlan({ subs: [sub('PLUS', 'CANCELED', new Date(now.getTime() + day))], grants: [], now }).plan).toBe('PLUS');
    expect(effectivePlan({ subs: [sub('PLUS', 'CANCELED', new Date(now.getTime() - 1000))], grants: [], now }).plan).toBe('FREE');
    expect(effectivePlan({ subs: [sub('PLUS', 'CANCELED', null)], grants: [], now }).plan).toBe('FREE');
  });

  it('keeps IN_GRACE_PERIOD and ignores the other states', () => {
    expect(effectivePlan({ subs: [sub('PRO', 'IN_GRACE_PERIOD')], grants: [], now }).plan).toBe('PRO');
    for (const state of ['ON_HOLD', 'PAUSED', 'EXPIRED', 'REVOKED', 'PENDING'] as const) {
      expect(effectivePlan({ subs: [sub('PRO', state)], grants: [], now }).plan).toBe('FREE');
    }
  });

  it('keeps ACTIVE and IN_GRACE_PERIOD within 24 h past expiry, drops them after', () => {
    expect(effectivePlan({ subs: [sub('PRO', 'ACTIVE', new Date(now.getTime() - 3600000))], grants: [], now }).plan).toBe('PRO');
    expect(effectivePlan({ subs: [sub('PRO', 'ACTIVE', new Date(now.getTime() - 2 * day))], grants: [], now }).plan).toBe('FREE');
    expect(effectivePlan({ subs: [sub('PRO', 'IN_GRACE_PERIOD', new Date(now.getTime() - 2 * day))], grants: [], now }).plan).toBe('FREE');
  });

  it('ignores revoked and not-yet-started grants, and honours open-ended ones', () => {
    expect(effectivePlan({ subs: [], grants: [grant('MAX', { revokedAt: new Date(now.getTime() - 1000) })], now }).plan).toBe('FREE');
    expect(effectivePlan({ subs: [], grants: [grant('MAX', { startsAt: new Date(now.getTime() + day) })], now }).plan).toBe('FREE');
    expect(effectivePlan({ subs: [], grants: [grant('MAX', { expiresAt: null })], now })).toEqual({ plan: 'MAX', source: 'grant', expiresAt: null });
  });

  it('prefers play on equal plans', () => {
    const s = sub('PRO', 'ACTIVE');
    expect(effectivePlan({ subs: [s], grants: [grant('PRO')], now }).source).toBe('play');
  });
});
