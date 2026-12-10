import { InvalidPurchaseError, type PlayClient, type PlaySubscription } from '../../src/play/play-client';
import type { RtdnVerifier } from '../../src/play/rtdn-verifier';

/** Tokens are registered with `set`; unknown tokens are invalid purchases. Acknowledging flips `acknowledged`, as Play does. */
export class FakePlayClient implements PlayClient {
  subs = new Map<string, PlaySubscription>();
  acknowledged: string[] = [];
  /** When set, acknowledge() throws it (and Play's flag stays false). */
  ackFailWith: Error | null = null;

  set(token: string, sub: Partial<PlaySubscription> = {}): void {
    this.subs.set(token, {
      productId: 'emo_plus',
      basePlanId: 'monthly',
      state: 'ACTIVE',
      expiresAt: new Date(Date.now() + 30 * 86_400_000),
      autoRenewing: true,
      acknowledged: false,
      linkedPurchaseToken: null,
      ...sub,
    });
  }

  async getSubscription(token: string): Promise<PlaySubscription> {
    const sub = this.subs.get(token);
    if (!sub) throw new InvalidPurchaseError('unknown token');
    return { ...sub };
  }

  async acknowledge(_productId: string, token: string): Promise<void> {
    if (this.ackFailWith) throw this.ackFailWith;
    this.acknowledged.push(token);
    const sub = this.subs.get(token);
    if (sub) sub.acknowledged = true;
  }
}

/** `Bearer ok` passes; anything else fails. */
export class FakeRtdnVerifier implements RtdnVerifier {
  async verify(header: string | undefined): Promise<boolean> {
    return header === 'Bearer ok';
  }
}
