import type { Auth } from 'firebase-admin/auth';
import type { Env } from '../config/env';
import { AuthUnavailableError, type FirebaseAdmin, type FirebaseVerifier, InvalidTokenError, type VerifiedIdentity } from './firebase-verifier';

const APP_NAME = 'emo-backend';

/**
 * Loaded and initialised on first use, so importing this module (or booting in tests with fakes) neither
 * needs credentials nor loads firebase-admin (whose ESM-only dependency Jest's CommonJS transform can't parse).
 */
async function firebaseAuth(env: Env): Promise<Auth> {
  const { cert, getApps, initializeApp } = await import('firebase-admin/app');
  const { getAuth } = await import('firebase-admin/auth');
  const existing = getApps().find((a) => a.name === APP_NAME);
  if (existing) return getAuth(existing);
  const credentials = env.GOOGLE_SERVICE_ACCOUNT_B64
    ? { credential: cert(JSON.parse(Buffer.from(env.GOOGLE_SERVICE_ACCOUNT_B64, 'base64').toString('utf8'))) }
    : {};
  return getAuth(initializeApp({ projectId: env.FIREBASE_PROJECT_ID, ...credentials }, APP_NAME));
}

/**
 * The only auth/* codes that describe the caller's token or account. Everything else (network, quota,
 * credential or project misconfiguration, codes added later) is an outage: answering 401 for those would
 * tell every driver to sign in again.
 */
const TOKEN_CODES = new Set([
  'auth/id-token-expired',
  'auth/id-token-revoked',
  'auth/invalid-id-token',
  'auth/argument-error',
  'auth/user-disabled',
  'auth/user-not-found',
]);

/** Maps an error from verifyIdToken to InvalidTokenError (401) or AuthUnavailableError (503). */
export function mapFirebaseError(err: unknown): InvalidTokenError | AuthUnavailableError {
  const code = (err as { code?: unknown } | null)?.code;
  const message = err instanceof Error ? err.message : String(err);
  if (typeof code === 'string' && TOKEN_CODES.has(code)) return new InvalidTokenError(message);
  return new AuthUnavailableError(typeof code === 'string' ? `${code}: ${message}` : message);
}

export class FirebaseAdminVerifier implements FirebaseVerifier {
  constructor(private readonly env: Env) {}

  async verify(idToken: string): Promise<VerifiedIdentity> {
    try {
      const decoded = await (await firebaseAuth(this.env)).verifyIdToken(idToken, true); // checkRevoked
      return { uid: decoded.uid, email: decoded.email ?? null, name: typeof decoded.name === 'string' ? decoded.name : null };
    } catch (err) {
      throw mapFirebaseError(err);
    }
  }
}

export class FirebaseAdminClient implements FirebaseAdmin {
  constructor(private readonly env: Env) {}

  async revokeRefreshTokens(uid: string): Promise<void> {
    await (await firebaseAuth(this.env)).revokeRefreshTokens(uid);
  }

  async deleteUser(uid: string): Promise<void> {
    try {
      await (await firebaseAuth(this.env)).deleteUser(uid);
    } catch (err) {
      if ((err as { code?: unknown } | null)?.code !== 'auth/user-not-found') throw err;
    }
  }
}
