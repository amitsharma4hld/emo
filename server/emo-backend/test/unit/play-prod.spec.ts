import { Logger } from '@nestjs/common';
import { loadEnv } from '../../src/config/env';
import { mapPlayState } from '../../src/play/play-client';
import { GoogleRtdnVerifier } from '../../src/play/rtdn-verifier';

describe('prod Play helpers', () => {
  it('maps Play subscription states and treats unknown ones as PENDING', () => {
    expect(mapPlayState('SUBSCRIPTION_STATE_ACTIVE')).toBe('ACTIVE');
    expect(mapPlayState('SUBSCRIPTION_STATE_IN_GRACE_PERIOD')).toBe('IN_GRACE_PERIOD');
    expect(mapPlayState('SUBSCRIPTION_STATE_PENDING_PURCHASE_CANCELED')).toBe('EXPIRED');
    expect(mapPlayState('SUBSCRIPTION_STATE_UNSPECIFIED')).toBe('PENDING');
    expect(mapPlayState(undefined)).toBe('PENDING');
  });

  it('rejects every push when RTDN_AUDIENCE is unset, and a missing or garbage bearer when set', async () => {
    const logged = jest.spyOn(Logger.prototype, 'error').mockImplementation(() => undefined);
    const base = { ...process.env };
    const unset = new GoogleRtdnVerifier(loadEnv({ ...base, RTDN_AUDIENCE: '' }));
    expect(await unset.verify('Bearer anything')).toBe(false);
    expect(await unset.verify('Bearer again')).toBe(false);
    expect(logged).toHaveBeenCalledTimes(1); // logs once
    logged.mockRestore();
    const set = new GoogleRtdnVerifier(loadEnv({ ...base, RTDN_AUDIENCE: 'https://example.test/v1/play/rtdn' }));
    expect(await set.verify(undefined)).toBe(false);
    expect(await set.verify('Bearer garbage')).toBe(false);
  });
});
