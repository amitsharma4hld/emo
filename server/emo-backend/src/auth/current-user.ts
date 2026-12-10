import { createParamDecorator, type ExecutionContext } from '@nestjs/common';
import type { FastifyRequest } from 'fastify';
import type { VerifiedIdentity } from './firebase-verifier';

export type AuthedRequest = FastifyRequest & { user: VerifiedIdentity };

/** The identity the FirebaseAuthGuard verified for this request. */
export const CurrentUser = createParamDecorator((_data: unknown, ctx: ExecutionContext): VerifiedIdentity => {
  return ctx.switchToHttp().getRequest<AuthedRequest>().user;
});
