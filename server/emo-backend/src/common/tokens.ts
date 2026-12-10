/** DI tokens for external services; tests replace them through createApp(overrides). */
export const FIREBASE_VERIFIER = Symbol('FIREBASE_VERIFIER');
export const PLAY_CLIENT = Symbol('PLAY_CLIENT');
export const RTDN_VERIFIER = Symbol('RTDN_VERIFIER');
export const BIGQUERY = Symbol('BIGQUERY');
export const FIREBASE_ADMIN = Symbol('FIREBASE_ADMIN');
export const CLOCK = Symbol('CLOCK');

export interface Clock {
  now(): Date;
}

export const systemClock: Clock = { now: () => new Date() };

export const DUMPER = Symbol('DUMPER');
