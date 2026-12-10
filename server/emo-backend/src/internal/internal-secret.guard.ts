import { type CanActivate, type ExecutionContext, Inject, Injectable } from '@nestjs/common';
import { createHash, timingSafeEqual } from 'node:crypto';
import { Errors } from '../common/errors';
import { ENV, type Env } from '../config/env';

const sha256 = (s: string) => createHash('sha256').update(s).digest();

/**
 * Machine-to-machine auth for /internal/*: `Authorization: Bearer <INTERNAL_SECRET>`. Authorization (unlike a
 * custom header) is redacted from Caddy's access log by default. Both sides are hashed so the compare is
 * constant-time and length-blind.
 */
@Injectable()
export class InternalSecretGuard implements CanActivate {
  constructor(@Inject(ENV) private readonly env: Env) {}

  canActivate(context: ExecutionContext): boolean {
    const header = context.switchToHttp().getRequest<{ headers: Record<string, string | string[] | undefined> }>().headers.authorization;
    const given = typeof header === 'string' && header.startsWith('Bearer ') ? header.slice(7).trim() : '';
    if (!given || !timingSafeEqual(sha256(given), sha256(this.env.INTERNAL_SECRET))) {
      throw Errors.unauthorized('INVALID_INTERNAL_SECRET', 'Invalid internal secret.');
    }
    return true;
  }
}
