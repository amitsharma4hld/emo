const test = require("node:test");
const assert = require("node:assert/strict");
const { generateKeyPair, SignJWT, exportJWK, createLocalJWKSet, errors } = require("jose");
const { createTokenVerifier, createDenylist, AuthUnavailableError } = require("../auth");

const PROJECT = "emopal-dc39f";

async function setup() {
  const { publicKey, privateKey } = await generateKeyPair("RS256");
  const jwk = { ...(await exportJWK(publicKey)), kid: "k1", alg: "RS256", use: "sig" };
  const jwks = createLocalJWKSet({ keys: [jwk] });
  const sign = (over = {}) => {
    const { aud = PROJECT, iss = `https://securetoken.google.com/${PROJECT}`, sub = "user-1", exp = "1h" } = over;
    const jwt = new SignJWT({}).setProtectedHeader({ alg: "RS256", kid: "k1" }).setIssuedAt().setIssuer(iss).setAudience(aud).setExpirationTime(exp);
    if (sub !== null) jwt.setSubject(sub);
    return jwt.sign(privateKey);
  };
  return { verifier: createTokenVerifier({ projectId: PROJECT, jwks }), sign };
}

test("valid token yields uid", async () => {
  const { verifier, sign } = await setup();
  assert.deepEqual(await verifier.verify(await sign()), { uid: "user-1" });
});

test("wrong audience, wrong issuer, expired, missing sub all throw", async () => {
  const { verifier, sign } = await setup();
  await assert.rejects(verifier.verify(await sign({ aud: "other" })));
  await assert.rejects(verifier.verify(await sign({ iss: "https://securetoken.google.com/other" })));
  await assert.rejects(verifier.verify(await sign({ exp: Math.floor(Date.now() / 1000) - 3600 })));
  await assert.rejects(verifier.verify(await sign({ sub: null })));
  await assert.rejects(verifier.verify("garbage"));
});

test("bad tokens are not reported as an outage", async () => {
  const { verifier, sign } = await setup();
  for (const t of [await sign({ aud: "other" }), "garbage"]) {
    await assert.rejects(verifier.verify(t), (e) => !(e instanceof AuthUnavailableError));
  }
});

test("a JWKS fetch failure (timeout, bad response, network) is an outage, not a bad token", async () => {
  const { sign } = await setup();
  const token = await sign();
  const failures = [
    () => new errors.JWKSTimeout(),
    () => new errors.JWKSInvalid("bad JWKS"),
    () => new errors.JOSEError("Expected 200 OK from the JSON Web Key Set HTTP response"),
    () => Object.assign(new Error("connect ECONNREFUSED"), { code: "ECONNREFUSED" }),
  ];
  for (const make of failures) {
    const verifier = createTokenVerifier({ projectId: PROJECT, jwks: async () => { throw make(); } });
    await assert.rejects(verifier.verify(token), AuthUnavailableError);
  }
});

const LIMITS = { FREE: { monthlyBudgetInr: 50 }, PLUS: { monthlyBudgetInr: 110 } };
const okFetch = (body) => async () => ({ ok: true, status: 200, json: async () => body });
const mk = (fetch, extra = {}) => createDenylist({ url: "http://b/internal/denylist", secret: "s", fetch, now: () => 0, ...extra });

test("fetch failing from the start allows everyone", async () => {
  const d = mk(async () => { throw new Error("down"); });
  await d.refresh();
  assert.deepEqual(d.decide("a"), { allow: true });
  assert.equal(d.limits(), null);
  assert.equal(d.planOf("a"), "FREE");
});

test("sends the internal secret as a Bearer token (proxies redact Authorization in access logs)", async () => {
  let seen;
  const d = mk(async (url, init) => { seen = { url, init }; return { ok: true, json: async () => ({ banned: [], plans: {}, spendInr: {}, limits: LIMITS }) }; });
  await d.refresh();
  assert.equal(seen.init.headers.authorization, "Bearer s");
  assert.equal(seen.init.headers["x-internal-secret"], undefined);
  assert.ok(seen.init.signal);
});

test("keeps last good data when later fetches fail or return non-200", async () => {
  let n = 0;
  const d = mk(async () => {
    n++;
    if (n === 1) return { ok: true, json: async () => ({ banned: ["bad"], plans: {}, spendInr: {}, limits: LIMITS }) };
    if (n === 2) throw new Error("down");
    return { ok: false, status: 500, json: async () => ({}) };
  });
  await d.refresh(); await d.refresh(); await d.refresh();
  assert.deepEqual(d.decide("bad"), { allow: false, reason: "banned" });
  assert.deepEqual(d.decide("good"), { allow: true });
});

test("spend ceiling is 1.5x the plan budget", async () => {
  const d = mk(okFetch({ banned: [], plans: { plus: "PLUS", p: "PLUS" }, spendInr: { a: 76, b: 74, c: 75, p: 160 }, limits: LIMITS }));
  await d.refresh();
  assert.deepEqual(d.decide("a"), { allow: false, reason: "spend" });
  assert.deepEqual(d.decide("b"), { allow: true });
  assert.deepEqual(d.decide("c"), { allow: false, reason: "spend" }); // exactly 1.5x trips (brief: >=)
  assert.deepEqual(d.decide("p"), { allow: true }); // 160 < 165
  assert.equal(d.planOf("p"), "PLUS");
});

test("banned wins over spend; malformed payload is ignored", async () => {
  const d = mk(okFetch({ banned: ["a"], plans: {}, spendInr: { a: 999 }, limits: LIMITS }));
  await d.refresh();
  assert.deepEqual(d.decide("a"), { allow: false, reason: "banned" });
  const bad = mk(okFetch({ nope: 1 }));
  await bad.refresh();
  assert.deepEqual(bad.decide("a"), { allow: true });
});

test("no limits yet means spend is not enforced", async () => {
  const d = mk(okFetch({ banned: [], plans: {}, spendInr: { a: 9999 } }));
  await d.refresh();
  assert.deepEqual(d.decide("a"), { allow: true });
});

test("start() polls on a timer that does not hold the process open", async () => {
  const d = mk(okFetch({ banned: ["x"], plans: {}, spendInr: {}, limits: LIMITS }), { refreshMs: 5 });
  d.start();
  await new Promise((r) => setTimeout(r, 40));
  assert.deepEqual(d.decide("x"), { allow: false, reason: "banned" });
  d.stop();
});
