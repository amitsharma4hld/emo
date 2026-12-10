import { Logger } from '@nestjs/common';
import type { Env } from '../config/env';

export interface RtdnVerifier {
  verify(authorizationHeader: string | undefined): Promise<boolean>;
}

/** Pub/Sub push OIDC: the bearer is a Google-signed ID token whose audience is the endpoint URL we configured. */
export class GoogleRtdnVerifier implements RtdnVerifier {
  private readonly logger = new Logger(GoogleRtdnVerifier.name);
  private warned = false;
  private client: Promise<import('google-auth-library').OAuth2Client> | null = null;

  constructor(private readonly env: Env) {}

  async verify(authorizationHeader: string | undefined): Promise<boolean> {
    const audience = this.env.RTDN_AUDIENCE;
    if (!audience) {
      if (!this.warned) {
        this.warned = true;
        this.logger.error('RTDN_AUDIENCE is not set: rejecting every Play notification.');
      }
      return false;
    }
    if (!authorizationHeader?.startsWith('Bearer ')) return false;
    const idToken = authorizationHeader.slice(7).trim();
    if (!idToken) return false;
    try {
      this.client ??= import('google-auth-library').then(({ OAuth2Client }) => new OAuth2Client());
      const ticket = await (await this.client).verifyIdToken({ idToken, audience });
      return ticket.getPayload()?.email_verified !== false;
    } catch {
      return false;
    }
  }
}
