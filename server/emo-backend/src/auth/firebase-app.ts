import type { Auth } from 'firebase-admin/auth';
import type { Env } from '../config/env';
import { type FirebaseAdmin, type FirebaseVerifier, InvalidTokenError, type VerifiedIdentity } from './firebase-verifier';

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

/** auth/* codes that describe the caller's token; the rest (network, internal) are outages. */
const OUTAGE_CODES = new Set(['auth/internal-error', 'auth/network-error', 'auth/service-unavailable']);

function isTokenProblem(err: unknown): boolean {
  const code = (err as { code?: unknown } | null)?.code;
  return typeof code === 'string' && code.startsWith('auth/') && !OUTAGE_CODES.has(code);
}

export class FirebaseAdminVerifier implements FirebaseVerifier {
  constructor(private readonly env: Env) {}

  async verify(idToken: string): Promise<VerifiedIdentity> {
    try {
      const decoded = await (await firebaseAuth(this.env)).verifyIdToken(idToken, true); // checkRevoked
      return { uid: decoded.uid, email: decoded.email ?? null, name: typeof decoded.name === 'string' ? decoded.name : null };
    } catch (err) {
      if (isTokenProblem(err)) throw new InvalidTokenError((err as Error).message); // includes auth/id-token-revoked
      throw err;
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
