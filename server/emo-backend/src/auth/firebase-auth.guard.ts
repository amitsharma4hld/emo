import { type CanActivate, type ExecutionContext, HttpStatus, Inject, Injectable, Logger } from '@nestjs/common';
import { AppError, Errors } from '../common/errors';
import { FIREBASE_VERIFIER } from '../common/tokens';
import type { AuthedRequest } from './current-user';
import { AuthUnavailableError, type FirebaseVerifier, InvalidTokenError } from './firebase-verifier';

/** Bearer Firebase ID token -> req.user. Says who the caller is; whether the account exists or is banned is the service's call. */
@Injectable()
export class FirebaseAuthGuard implements CanActivate {
  private readonly logger = new Logger(FirebaseAuthGuard.name);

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
      if (err instanceof AuthUnavailableError) {
        this.logger.error(`Token verification unavailable: ${err.message.slice(0, 300)}`);
        throw unavailable(); // the app retries; never a bogus "sign in again"
      }
      throw err;
    }
    return true;
  }
}

const invalid = () => Errors.unauthorized('INVALID_TOKEN', 'Sign in again to continue.');
const unavailable = () => new AppError(HttpStatus.SERVICE_UNAVAILABLE, 'AUTH_UNAVAILABLE', 'Sign-in checks are unavailable right now. Try again shortly.');
