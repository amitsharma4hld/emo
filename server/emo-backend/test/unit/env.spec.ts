import { loadEnv } from '../../src/config/env';

describe('loadEnv', () => {
  it('rejects an INTERNAL_SECRET shorter than 32 characters', () => {
    expect(() => loadEnv({ ...process.env, INTERNAL_SECRET: 'x'.repeat(31) })).toThrow(/INTERNAL_SECRET/);
  });

  it('accepts a 32-character INTERNAL_SECRET', () => {
    expect(loadEnv({ ...process.env, INTERNAL_SECRET: 'x'.repeat(32) }).INTERNAL_SECRET).toHaveLength(32);
  });
});
