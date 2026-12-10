import { type ExecutionContext, Logger } from '@nestjs/common';
import { mapFirebaseError } from '../../src/auth/firebase-app';
import { FirebaseAuthGuard } from '../../src/auth/firebase-auth.guard';
import { AuthUnavailableError, type FirebaseVerifier, InvalidTokenError } from '../../src/auth/firebase-verifier';
import { AppError } from '../../src/common/errors';

const firebaseError = (code: string) => Object.assign(new Error(`firebase says ${code}`), { code });

describe('mapFirebaseError', () => {
  it.each(['auth/id-token-expired', 'auth/id-token-revoked', 'auth/invalid-id-token', 'auth/argument-error', 'auth/user-disabled', 'auth/user-not-found'])(
    '%s is the caller\'s token: InvalidTokenError',
    (code) => {
      expect(mapFirebaseError(firebaseError(code))).toBeInstanceOf(InvalidTokenError);
    },
  );

  it.each([
    'auth/internal-error',
    'auth/network-error',
    'auth/service-unavailable',
    'auth/invalid-credential',
    'auth/project-not-found',
    'auth/quota-exceeded',
    'auth/insufficient-permission',
    'auth/some-future-code',
    'app/invalid-credential',
  ])('%s is an outage: AuthUnavailableError', (code) => {
    expect(mapFirebaseError(firebaseError(code))).toBeInstanceOf(AuthUnavailableError);
  });

  it('an error without a code (network, JSON parse) is an outage', () => {
    expect(mapFirebaseError(new Error('socket hang up'))).toBeInstanceOf(AuthUnavailableError);
    expect(mapFirebaseError('weird')).toBeInstanceOf(AuthUnavailableError);
  });
});

describe('FirebaseAuthGuard', () => {
  const contextWith = (authorization?: string) =>
    ({ switchToHttp: () => ({ getRequest: () => ({ headers: { authorization } }) }) }) as unknown as ExecutionContext;
  const guardThrowing = (err: Error) => new FirebaseAuthGuard({ verify: async () => Promise.reject(err) } as FirebaseVerifier);
  const statusOf = async (p: Promise<unknown>) => {
    try {
      await p;
      return null;
    } catch (e) {
      return e instanceof AppError ? { status: e.status, code: e.code } : e;
    }
  };

  it('a bad token is 401 INVALID_TOKEN', async () => {
    expect(await statusOf(guardThrowing(new InvalidTokenError('x')).canActivate(contextWith('Bearer t')))).toEqual({ status: 401, code: 'INVALID_TOKEN' });
  });

  it('a verifier outage is 503 AUTH_UNAVAILABLE, never "sign in again"', async () => {
    const logged = jest.spyOn(Logger.prototype, 'error').mockImplementation(() => undefined);
    expect(await statusOf(guardThrowing(new AuthUnavailableError('quota')).canActivate(contextWith('Bearer t')))).toEqual({ status: 503, code: 'AUTH_UNAVAILABLE' });
    expect(logged).toHaveBeenCalled();
    logged.mockRestore();
  });
});
