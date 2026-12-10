// Sign-in and account standing for the proxy: Firebase ID token verification, plus a cached view
// of the EMO backend's denylist (bans, plans, month-to-date spend, plan limits).
//
// jose 5.x still ships CommonJS, so it is require()d directly (pinned in package.json).

const { createRemoteJWKSet, jwtVerify, errors } = require("jose");

const JWKS_URL = "https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com";
const SPEND_CEILING_FACTOR = 1.5;
const FETCH_TIMEOUT_MS = 5000;

// Google's signing keys could not be fetched: nobody's token can be checked right now. Callers
// answer 503 so the app retries instead of signing the driver out.
class AuthUnavailableError extends Error {}

// jose codes that mean the key set itself could not be loaded (timeout, malformed or non-200 response).
const OUTAGE_CODES = new Set(["ERR_JWKS_TIMEOUT", "ERR_JWKS_INVALID", "ERR_JOSE_GENERIC"]);

// A jose error other than the outage codes describes the token; anything else (a network error from
// the JWKS fetch) is an outage.
function isTokenProblem(e) {
  return e instanceof errors.JOSEError && !OUTAGE_CODES.has(e.code);
}

// `jwks` is a jose key resolver; tests inject createLocalJWKSet(...) so nothing touches the network.
// Throws AuthUnavailableError for an outage; any other error means the token is not acceptable.
function createTokenVerifier({ projectId, jwksUrl = JWKS_URL, jwks }) {
  const keys = jwks || createRemoteJWKSet(new URL(jwksUrl));
  return {
    async verify(token) {
      let payload;
      try {
        ({ payload } = await jwtVerify(token, keys, {
          issuer: `https://securetoken.google.com/${projectId}`,
          audience: projectId,
          algorithms: ["RS256"],
        }));
      } catch (e) {
        if (isTokenProblem(e)) throw e;
        throw new AuthUnavailableError(`signing keys unavailable: ${e && e.message}`);
      }
      if (typeof payload.sub !== "string" || !payload.sub) throw new errors.JWTInvalid("token has no subject");
      return { uid: payload.sub };
    },
  };
}

// Fails open: before the first good fetch everyone is allowed; after it, failures keep the last
// good data so bans and spend ceilings survive a backend outage.
function createDenylist({ url, secret, fetch, now = Date.now, refreshMs = 60000, log = console }) {
  let data = null;
  let timer = null;

  async function refresh() {
    try {
      const res = await fetch(url, {
        // Authorization, unlike a custom header, is redacted from Caddy's access log by default.
        headers: { authorization: `Bearer ${secret}` },
        signal: AbortSignal.timeout(FETCH_TIMEOUT_MS),
      });
      if (!res.ok) throw new Error(`HTTP ${res.status}`);
      const body = await res.json();
      if (!body || !Array.isArray(body.banned)) throw new Error("unexpected payload");
      data = {
        banned: new Set(body.banned),
        plans: body.plans && typeof body.plans === "object" ? body.plans : {},
        spendInr: body.spendInr && typeof body.spendInr === "object" ? body.spendInr : {},
        limits: body.limits && typeof body.limits === "object" ? body.limits : null,
        fetchedAt: now(),
      };
    } catch (e) {
      log.error(`denylist refresh failed (keeping ${data ? "last good data" : "fail-open"}): ${e.message}`);
    }
  }

  function planOf(uid) {
    return (data && data.plans[uid]) || "FREE";
  }

  function decide(uid) {
    if (!data) return { allow: true };
    if (data.banned.has(uid)) return { allow: false, reason: "banned" };
    const budget = data.limits && data.limits[planOf(uid)] && data.limits[planOf(uid)].monthlyBudgetInr;
    const spent = data.spendInr[uid];
    if (typeof budget === "number" && typeof spent === "number" && spent >= budget * SPEND_CEILING_FACTOR) {
      return { allow: false, reason: "spend" };
    }
    return { allow: true };
  }

  return {
    refresh,
    start() {
      refresh();
      timer = setInterval(refresh, refreshMs);
      timer.unref();
    },
    stop() {
      if (timer) clearInterval(timer);
      timer = null;
    },
    decide,
    planOf,
    limits: () => (data ? data.limits : null),
  };
}

module.exports = { createTokenVerifier, createDenylist, AuthUnavailableError };
