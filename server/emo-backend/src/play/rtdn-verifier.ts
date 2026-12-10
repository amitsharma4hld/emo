import { Logger } from '@nestjs/common';
import type { Env } from '../config/env';

export interface RtdnVerifier {
  verify(authorizationHeader: string | undefined): Promise<boolean>;
}

/** The slice of google-auth-library's OAuth2Client the verifier uses; tests stub it. */
export interface IdTokenChecker {
  verifyIdToken(opts: { idToken: string; audience: string }): Promise<{ getPayload(): { email?: string; email_verified?: boolean } | undefined }>;
}

/**
 * Pub/Sub push OIDC: the bearer is a Google-signed ID token. Anyone can mint one for any audience, so we also
 * require it to come from our push subscription's service account, with a verified email.
 */
export class GoogleRtdnVerifier implements RtdnVerifier {
  private readonly logger = new Logger(GoogleRtdnVerifier.name);
  private warned = false;
  private client: Promise<IdTokenChecker> | null = null;

  constructor(
    private readonly env: Env,
    checker?: IdTokenChecker,
  ) {
    if (checker) this.client = Promise.resolve(checker);
  }

  async verify(authorizationHeader: string | undefined): Promise<boolean> {
    const { RTDN_AUDIENCE: audience, RTDN_SERVICE_ACCOUNT_EMAIL: email } = this.env;
    if (!audience || !email) {
      if (!this.warned) {
        this.warned = true;
        this.logger.error('RTDN_AUDIENCE or RTDN_SERVICE_ACCOUNT_EMAIL is not set: rejecting every Play notification.');
      }
      return false;
    }
    if (!authorizationHeader?.startsWith('Bearer ')) return false;
    const idToken = authorizationHeader.slice(7).trim();
    if (!idToken) return false;
    try {
      this.client ??= import('google-auth-library').then(({ OAuth2Client }) => new OAuth2Client());
      const ticket = await (await this.client).verifyIdToken({ idToken, audience });
      const payload = ticket.getPayload();
      return payload?.email === email && payload.email_verified === true;
    } catch {
      return false;
    }
  }
}
