export interface VerifiedIdentity {
  uid: string;
  email: string | null;
  name: string | null;
}

/** The token is not acceptable (malformed, expired, revoked, wrong project). Maps to 401 INVALID_TOKEN. */
export class InvalidTokenError extends Error {}

export interface FirebaseVerifier {
  /** Throws InvalidTokenError for a bad token; any other error is an outage and surfaces as a 500. */
  verify(idToken: string): Promise<VerifiedIdentity>;
}

export interface FirebaseAdmin {
  revokeRefreshTokens(uid: string): Promise<void>;
  deleteUser(uid: string): Promise<void>;
}
