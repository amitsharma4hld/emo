import { type CanActivate, type ExecutionContext, Inject, Injectable } from '@nestjs/common';
import { Errors } from '../common/errors';
import { FIREBASE_VERIFIER } from '../common/tokens';
import type { AuthedRequest } from './current-user';
import { type FirebaseVerifier, InvalidTokenError } from './firebase-verifier';

/** Bearer Firebase ID token -> req.user. Says who the caller is; whether the account exists or is banned is the service's call. */
@Injectable()
export class FirebaseAuthGuard implements CanActivate {
  constructor(@Inject(FIREBASE_VERIFIER) private readonly verifier: FirebaseVerifier) {}

  async canActivate(context: ExecutionContext): Promise<boolean> {
    const req = context.switchToHttp().getRequest<AuthedRequest>();
    const header = req.headers.authorization;
    if (!header?.startsWith('Bearer ')) throw invalid();
    const token = header.slice(7).trim();
    if (!token) throw invalid();
    try {
      req.user = await this.verifier.verify(token);
    } catch (err) {
      if (err instanceof InvalidTokenError) throw invalid();
      throw err; // verifier outage: a 500, not a bogus "sign in again"
    }
    return true;
  }
}

const invalid = () => Errors.unauthorized('INVALID_TOKEN', 'Sign in again to continue.');
