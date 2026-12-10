import { Body, Controller, Headers, HttpCode, Inject, Logger, Post } from '@nestjs/common';
import { Errors } from '../common/errors';
import { RTDN_VERIFIER } from '../common/tokens';
import type { RtdnVerifier } from './rtdn-verifier';
import { SubscriptionsService } from './subscriptions.service';

/** Decoded Pub/Sub payload; only the fields that name a purchase token matter. */
function purchaseTokenOf(body: unknown): { token: string; voided: boolean } | 'test' | null {
  const message = (body as { message?: { data?: unknown } } | null)?.message;
  if (typeof message?.data !== 'string') return null;
  let payload: unknown;
  try {
    payload = JSON.parse(Buffer.from(message.data, 'base64').toString('utf8'));
  } catch {
    return null;
  }
  if (typeof payload !== 'object' || payload === null || Array.isArray(payload)) return null;
  const p = payload as { testNotification?: unknown; subscriptionNotification?: { purchaseToken?: unknown }; voidedPurchaseNotification?: { purchaseToken?: unknown } };
  if (p.testNotification) return 'test';
  const sub = p.subscriptionNotification?.purchaseToken;
  if (typeof sub === 'string' && sub) return { token: sub, voided: false };
  const voided = p.voidedPurchaseNotification?.purchaseToken;
  if (typeof voided === 'string' && voided) return { token: voided, voided: true };
  return null;
}

/** Google Play real-time developer notifications via Pub/Sub push. Public: authenticated only by the push OIDC bearer. */
@Controller('v1/play')
export class RtdnController {
  private readonly logger = new Logger(RtdnController.name);

  constructor(
    @Inject(RTDN_VERIFIER) private readonly verifier: RtdnVerifier,
    private readonly subscriptions: SubscriptionsService,
  ) {}

  @Post('rtdn')
  @HttpCode(204)
  async receive(@Headers('authorization') authorization: string | undefined, @Body() body: unknown): Promise<void> {
    if (!(await this.verifier.verify(authorization))) throw Errors.unauthorized('INVALID_OIDC', 'Invalid Pub/Sub credentials.');
    const parsed = purchaseTokenOf(body);
    if (parsed === 'test') return;
    if (!parsed) {
      // Pub/Sub redelivers every non-2xx forever, so a message we cannot use is acknowledged and logged.
      this.logger.warn('Ignoring an RTDN push with no usable notification.');
      return;
    }
    await this.subscriptions.refresh(parsed.token, { voided: parsed.voided });
  }
}
