import { type FirebaseAdmin, type FirebaseVerifier, InvalidTokenError, type VerifiedIdentity } from '../../src/auth/firebase-verifier';

/** `tok-<uid>` verifies as that uid; anything else is rejected. */
export class FakeFirebaseVerifier implements FirebaseVerifier {
  async verify(idToken: string): Promise<VerifiedIdentity> {
    const uid = /^tok-(.+)$/.exec(idToken)?.[1];
    if (!uid) throw new InvalidTokenError('bad token');
    return { uid, email: `${uid}@example.com`, name: `User ${uid}` };
  }
}

export class FakeFirebaseAdmin implements FirebaseAdmin {
  revoked: string[] = [];
  deleted: string[] = [];
  async revokeRefreshTokens(uid: string): Promise<void> {
    this.revoked.push(uid);
  }
  async deleteUser(uid: string): Promise<void> {
    this.deleted.push(uid);
  }
}
