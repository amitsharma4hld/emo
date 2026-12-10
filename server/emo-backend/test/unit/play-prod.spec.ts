import { Logger } from '@nestjs/common';
import { loadEnv } from '../../src/config/env';
import { mapPlayState } from '../../src/play/play-client';
import { GoogleRtdnVerifier, type IdTokenChecker } from '../../src/play/rtdn-verifier';

const AUD = 'https://example.test/v1/play/rtdn';
const EMAIL = 'pubsub-push@emo-test.iam.gserviceaccount.com';
const checker = (payload: { email?: string; email_verified?: boolean } | Error): IdTokenChecker => ({
  verifyIdToken: async ({ audience }) => {
    expect(audience).toBe(AUD);
    if (payload instanceof Error) throw payload;
    return { getPayload: () => payload };
  },
});

describe('prod Play helpers', () => {
  it('maps Play subscription states and treats unknown ones as PENDING', () => {
    expect(mapPlayState('SUBSCRIPTION_STATE_ACTIVE')).toBe('ACTIVE');
    expect(mapPlayState('SUBSCRIPTION_STATE_IN_GRACE_PERIOD')).toBe('IN_GRACE_PERIOD');
    expect(mapPlayState('SUBSCRIPTION_STATE_PENDING_PURCHASE_CANCELED')).toBe('EXPIRED');
    expect(mapPlayState('SUBSCRIPTION_STATE_UNSPECIFIED')).toBe('PENDING');
    expect(mapPlayState(undefined)).toBe('PENDING');
  });

  it('rejects every push when RTDN_AUDIENCE or RTDN_SERVICE_ACCOUNT_EMAIL is unset, logging once', async () => {
    const logged = jest.spyOn(Logger.prototype, 'error').mockImplementation(() => undefined);
    const base = { ...process.env, RTDN_AUDIENCE: AUD, RTDN_SERVICE_ACCOUNT_EMAIL: EMAIL };
    const noAudience = new GoogleRtdnVerifier(loadEnv({ ...base, RTDN_AUDIENCE: '' }), checker({ email: EMAIL, email_verified: true }));
    expect(await noAudience.verify('Bearer anything')).toBe(false);
    expect(await noAudience.verify('Bearer again')).toBe(false);
    expect(logged).toHaveBeenCalledTimes(1);
    const noEmail = new GoogleRtdnVerifier(loadEnv({ ...base, RTDN_SERVICE_ACCOUNT_EMAIL: '' }), checker({ email: EMAIL, email_verified: true }));
    expect(await noEmail.verify('Bearer anything')).toBe(false);
    logged.mockRestore();
  });

  describe('with both env vars set', () => {
    const verifier = (payload: { email?: string; email_verified?: boolean } | Error) =>
      new GoogleRtdnVerifier(loadEnv({ ...process.env, RTDN_AUDIENCE: AUD, RTDN_SERVICE_ACCOUNT_EMAIL: EMAIL }), checker(payload));

    it('accepts the configured service account with a verified email', async () => {
      expect(await verifier({ email: EMAIL, email_verified: true }).verify('Bearer tok')).toBe(true);
    });

    it('rejects a wrong email, an unverified email, a failed verification and a missing bearer', async () => {
      expect(await verifier({ email: 'attacker@example.com', email_verified: true }).verify('Bearer tok')).toBe(false);
      expect(await verifier({ email: EMAIL, email_verified: false }).verify('Bearer tok')).toBe(false);
      expect(await verifier({ email: EMAIL }).verify('Bearer tok')).toBe(false);
      expect(await verifier(new Error('bad signature')).verify('Bearer tok')).toBe(false);
      expect(await verifier({ email: EMAIL, email_verified: true }).verify(undefined)).toBe(false);
    });
  });
});
