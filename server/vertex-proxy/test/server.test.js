process.env.GOOGLE_CLOUD_PROJECT = "test-project";
process.env.EMO_APP_KEY = "k".repeat(32);
process.env.PLAN_LIMITS_JSON = JSON.stringify({ FREE: { dailyTurns: 1 } });

const test = require("node:test");
const assert = require("node:assert/strict");
const { WebSocket } = require("ws");
const { createServer } = require("../server");
const { AuthUnavailableError } = require("../auth");

const KEY = "k".repeat(32);
const LIMITS = { FREE: { dailyTurns: 10, monthlyBudgetInr: 50 } };

const verifier = {
  async verify(token) {
    if (token.startsWith("good-")) return { uid: token.slice(5) };
    if (token === "outage") throw new AuthUnavailableError("JWKS unreachable");
    throw new Error("bad token");
  },
};
const decisions = {
  banned: { allow: false, reason: "banned" },
  broke: { allow: false, reason: "spend" },
};
const denylist = {
  decide: (uid) => decisions[uid] || { allow: true },
  limits: () => denylist.currentLimits,
  currentLimits: LIMITS,
};

let server, base;
test.before(async () => {
  server = createServer({ verifier, denylist });
  await new Promise((r) => server.listen(0, "127.0.0.1", r));
  base = `127.0.0.1:${server.address().port}`;
});
test.after(() => server.close());

const call = (path, { method = "POST", key = KEY, token, body = "{}" } = {}) =>
  fetch(`http://${base}${path}`, {
    method,
    headers: { ...(key ? { "x-emo-key": key } : {}), ...(token ? { authorization: `Bearer ${token}` } : {}) },
    body: method === "GET" ? undefined : body,
  });

const MODEL = "/v1/models/gemini-2.5-flash:generateContent";

test("health needs nothing", async () => {
  assert.equal((await call("/health", { method: "GET", key: null })).status, 200);
});

test("plan-limits needs the key only and serves denylist limits", async () => {
  assert.equal((await call("/v1/plan-limits", { method: "GET", key: null })).status, 401);
  const res = await call("/v1/plan-limits", { method: "GET" });
  assert.equal(res.status, 200);
  assert.deepEqual(await res.json(), LIMITS);
});

test("plan-limits falls back to PLAN_LIMITS_JSON without denylist limits", async () => {
  denylist.currentLimits = null;
  try {
    assert.deepEqual(await (await call("/v1/plan-limits", { method: "GET" })).json(), { FREE: { dailyTurns: 1 } });
  } finally {
    denylist.currentLimits = LIMITS;
  }
});

test("token routes need the app key and a valid token", async () => {
  assert.equal((await call("/v1/telemetry", { key: null, token: "good-u1" })).status, 401);
  assert.equal((await call("/v1/telemetry")).status, 401);
  assert.equal((await call("/v1/telemetry", { token: "nope" })).status, 401);
  assert.equal((await call(MODEL, { token: "nope" })).status, 401);
  assert.equal((await call("/v1/telemetry", { token: "good-u1" })).status, 202);
});

test("banned: 403 ACCOUNT_SUSPENDED on model and telemetry routes", async () => {
  for (const path of [MODEL, "/v1/telemetry"]) {
    const res = await call(path, { token: "good-banned" });
    assert.equal(res.status, 403);
    assert.deepEqual(await res.json(), { error: "ACCOUNT_SUSPENDED" });
  }
});

test("over the spend ceiling: 429 MONTHLY_LIMIT on model routes only", async () => {
  const res = await call(MODEL, { token: "good-broke" });
  assert.equal(res.status, 429);
  assert.deepEqual(await res.json(), { error: "MONTHLY_LIMIT" });
  assert.equal((await call("/v1/telemetry", { token: "good-broke" })).status, 202);
});

function upgradeStatus(query, headers) {
  return new Promise((resolve) => {
    const ws = new WebSocket(`ws://${base}/v1/live${query}`, { headers });
    ws.on("unexpected-response", (_req, res) => { resolve(res.statusCode); ws.terminate(); });
    ws.on("open", () => { resolve(101); ws.terminate(); });
    ws.on("error", () => {});
  });
}

test("live upgrade: key, header token, ban, spend and auth outage", async () => {
  assert.equal(await upgradeStatus("", { "x-emo-key": KEY }), 401);
  assert.equal(await upgradeStatus("", { "x-emo-key": KEY, authorization: "Bearer nope" }), 401);
  assert.equal(await upgradeStatus("", { authorization: "Bearer good-u1" }), 401);
  assert.equal(await upgradeStatus("", { "x-emo-key": KEY, authorization: "Bearer good-banned" }), 403);
  assert.equal(await upgradeStatus("", { "x-emo-key": KEY, authorization: "Bearer good-broke" }), 429);
  assert.equal(await upgradeStatus("", { "x-emo-key": KEY, authorization: "Bearer outage" }), 503);
  assert.equal(await upgradeStatus("", { "x-emo-key": KEY, authorization: "Bearer good-u1" }), 101);
});

test("access_token in the query string is never accepted (URLs end up in request logs)", async () => {
  assert.equal(await upgradeStatus("?access_token=good-u1", { "x-emo-key": KEY }), 401);
  assert.equal(await upgradeStatus("?access_token=good-u1", { "x-emo-key": KEY, authorization: "Bearer nope" }), 401);
});

test("an auth outage (JWKS unreachable) answers 503 AUTH_UNAVAILABLE, not 401", async () => {
  for (const path of [MODEL, "/v1/telemetry"]) {
    const res = await call(path, { token: "outage" });
    assert.equal(res.status, 503);
    assert.deepEqual(await res.json(), { error: "AUTH_UNAVAILABLE" });
  }
});

test("telemetry user_id comes from the token, not the body", async () => {
  const lines = [];
  const orig = console.log;
  console.log = (l) => lines.push(l);
  try {
    await call("/v1/telemetry", { token: "good-real", body: JSON.stringify({ user_id: "spoofed", turns: 3 }) });
  } finally {
    console.log = orig;
  }
  const row = JSON.parse(lines.find((l) => String(l).includes("emo_session"))).emo_session;
  assert.equal(row.user_id, "real");
  assert.equal(row.turns, 3);
});
