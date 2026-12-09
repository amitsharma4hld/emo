// EmoPal's Vertex AI proxy. No Google credential ships in the APK: the app authenticates to this
// service with an `x-emo-key` header, and this calls Vertex as the Cloud Run service's own
// identity. Three routes, all deliberately narrow:
//
// 1. POST /v1/models/<gemini-*>:generateContent: the text engine's REST calls, forwarded as-is.
// 2. WebSocket /v1/live: a byte-for-byte relay to Vertex AI Live (BidiGenerateContent). The only
//    thing it touches is `setup.model` in the first message, expanding a bare `gemini-*` id to
//    the project's full resource name, so the app never needs to know the project or region.
// 3. POST /v1/telemetry: one row per conversation session (token counts, audio seconds, latency
//    numbers; never audio or transcripts), streamed into BigQuery for the fleet cost model.
//    Always logged as structured JSON too, so Cloud Logging has it even without BigQuery.
//
// A leaked app key can spend Gemini quota and write telemetry rows, nothing else; rotating it is
// one redeploy (deploy.sh).

const http = require("node:http");
const crypto = require("node:crypto");
const { WebSocketServer, WebSocket } = require("ws");

const PORT = Number(process.env.PORT || 8080);
const PROJECT = process.env.GOOGLE_CLOUD_PROJECT;
const LOCATION = process.env.VERTEX_LOCATION || "global";
// Live isn't served on `global`; asia-south1 lists gemini-3.8-live and is closest to the drivers.
const LIVE_LOCATION = process.env.VERTEX_LIVE_LOCATION || "asia-south1";
const APP_KEY = process.env.EMO_APP_KEY || "";
const BQ_DATASET = process.env.BQ_DATASET || "";
const BQ_TABLE = process.env.BQ_TABLE || "";
const MAX_BODY_BYTES = 12 * 1024 * 1024; // camera frames go through generateWithImage
const MAX_TELEMETRY_BYTES = 16 * 1024;
const MAX_LIVE_FRAME_BYTES = 4 * 1024 * 1024;
const ROUTE = /^\/v1\/models\/(gemini-[A-Za-z0-9.\-]+):generateContent$/;
const MODEL_ID = /^gemini-[A-Za-z0-9.\-]+$/;

if (!PROJECT || APP_KEY.length < 32) {
  console.error("GOOGLE_CLOUD_PROJECT and a 32+ char EMO_APP_KEY are required");
  process.exit(1);
}

let cached = { token: "", expiresAt: 0 };

// Cloud Run's metadata server mints tokens for the service's attached service account.
async function accessToken() {
  if (Date.now() < cached.expiresAt - 60_000) return cached.token;
  const res = await fetch(
    "http://metadata.google.internal/computeMetadata/v1/instance/service-accounts/default/token",
    { headers: { "Metadata-Flavor": "Google" } }
  );
  if (!res.ok) throw new Error(`metadata token: HTTP ${res.status}`);
  const body = await res.json();
  cached = { token: body.access_token, expiresAt: Date.now() + body.expires_in * 1000 };
  return cached.token;
}

function keyMatches(given) {
  const a = Buffer.from(String(given || ""));
  const b = Buffer.from(APP_KEY);
  return a.length === b.length && crypto.timingSafeEqual(a, b);
}

function send(res, status, obj) {
  res.writeHead(status, { "content-type": "application/json" });
  res.end(JSON.stringify(obj));
}

async function readBody(req, res, limit) {
  const chunks = [];
  let size = 0;
  for await (const chunk of req) {
    size += chunk.length;
    if (size > limit) {
      send(res, 413, { error: { code: 413, status: "INVALID_ARGUMENT", message: "Body too large" } });
      return null;
    }
    chunks.push(chunk);
  }
  return Buffer.concat(chunks);
}

// ── 1. generateContent ──────────────────────────────────────────────────────────────────────

async function generateContent(req, res, model) {
  const started = Date.now();
  const body = await readBody(req, res, MAX_BODY_BYTES);
  if (!body) return;
  const host = LOCATION === "global" ? "aiplatform.googleapis.com" : `${LOCATION}-aiplatform.googleapis.com`;
  const url = `https://${host}/v1beta1/projects/${PROJECT}/locations/${LOCATION}/publishers/google/models/${model}:generateContent`;
  try {
    const upstream = await fetch(url, {
      method: "POST",
      headers: { authorization: `Bearer ${await accessToken()}`, "content-type": "application/json" },
      body,
    });
    const text = await upstream.text();
    // Vertex's own status and error body pass through untouched: GeminiClient's fallback
    // logic matches on them ("429", "RESOURCE_EXHAUSTED", ...).
    res.writeHead(upstream.status, { "content-type": "application/json" });
    res.end(text);
    console.log(`${model} -> ${upstream.status} in ${Date.now() - started}ms`);
  } catch (e) {
    console.error(`${model} failed: ${e.message}`);
    send(res, 502, { error: { code: 502, status: "UNAVAILABLE", message: "Upstream failed" } });
  }
}

// ── 3. telemetry ────────────────────────────────────────────────────────────────────────────

// Only these keys reach BigQuery or the logs: numbers and short labels, never text the driver said.
const TELEMETRY_FIELDS = {
  session_id: "string", install_id: "string", engine: "string", model: "string", route: "string",
  started_at: "string", duration_s: "number", drive_minutes: "number", turns: "number",
  input_audio_s: "number", output_audio_s: "number",
  prompt_tokens: "number", response_tokens: "number", total_tokens: "number",
  input_audio_tokens: "number", output_audio_tokens: "number", input_text_tokens: "number",
  output_text_tokens: "number", tool_calls: "number", tool_failures: "number",
  tool_cancellations: "number", interruptions: "number", false_interruptions: "number",
  latency_p50_ms: "number", latency_p90_ms: "number", interrupt_p50_ms: "number",
  reconnects: "number", est_cost_usd: "number", app_version: "string",
  plan: "string", lite_turns: "number", live_turns: "number", reader_turns: "number",
  shortcut_turns: "number", capped_turns: "number", cached_tokens: "number", cost_inr: "number",
};

function cleanRow(raw) {
  const row = {};
  for (const [key, type] of Object.entries(TELEMETRY_FIELDS)) {
    const v = raw[key];
    if (type === "number" && typeof v === "number" && Number.isFinite(v)) row[key] = v;
    if (type === "string" && typeof v === "string") row[key] = v.slice(0, 120);
  }
  return row;
}

async function telemetry(req, res) {
  const body = await readBody(req, res, MAX_TELEMETRY_BYTES);
  if (!body) return;
  let row;
  try {
    row = cleanRow(JSON.parse(body.toString("utf8")));
  } catch {
    return send(res, 400, { error: { code: 400, status: "INVALID_ARGUMENT", message: "Bad JSON" } });
  }
  row.received_at = new Date().toISOString();
  console.log(JSON.stringify({ severity: "INFO", message: "emo_session", emo_session: row }));
  if (!BQ_DATASET || !BQ_TABLE) return send(res, 202, { stored: "logs" });
  try {
    const url = `https://bigquery.googleapis.com/bigquery/v2/projects/${PROJECT}/datasets/${BQ_DATASET}/tables/${BQ_TABLE}/insertAll`;
    const upstream = await fetch(url, {
      method: "POST",
      headers: { authorization: `Bearer ${await accessToken()}`, "content-type": "application/json" },
      body: JSON.stringify({ rows: [{ insertId: row.session_id, json: row }] }),
    });
    const result = await upstream.json().catch(() => ({}));
    if (!upstream.ok || result.insertErrors) {
      console.error(`bigquery insert failed: ${upstream.status} ${JSON.stringify(result).slice(0, 500)}`);
      return send(res, 202, { stored: "logs" });
    }
    send(res, 200, { stored: "bigquery" });
  } catch (e) {
    console.error(`bigquery insert failed: ${e.message}`);
    send(res, 202, { stored: "logs" });
  }
}

// Per-plan limit overrides the app merges over its built-in defaults; {} means "use defaults".
function planLimits() {
  try {
    const v = JSON.parse(process.env.PLAN_LIMITS_JSON || "{}");
    if (v && typeof v === "object" && !Array.isArray(v)) return v;
    console.error("PLAN_LIMITS_JSON must be a JSON object");
    return {};
  } catch (e) {
    console.error(`PLAN_LIMITS_JSON is not valid JSON: ${e.message}`);
    return {};
  }
}

// ── HTTP routing ────────────────────────────────────────────────────────────────────────────

const server = http.createServer(async (req, res) => {
  if (req.method === "GET" && req.url === "/health") return send(res, 200, { ok: true });
  if (req.method === "GET" && req.url === "/v1/plan-limits") {
    if (!keyMatches(req.headers["x-emo-key"])) {
      return send(res, 401, { error: { code: 401, status: "UNAUTHENTICATED", message: "Bad app key" } });
    }
    return send(res, 200, planLimits());
  }
  if (req.method !== "POST") return send(res, 404, { error: { code: 404, status: "NOT_FOUND", message: "Unknown route" } });
  if (!keyMatches(req.headers["x-emo-key"])) {
    return send(res, 401, { error: { code: 401, status: "UNAUTHENTICATED", message: "Bad app key" } });
  }
  const match = ROUTE.exec(req.url || "");
  if (match) return generateContent(req, res, match[1]);
  if (req.url === "/v1/telemetry") return telemetry(req, res);
  send(res, 404, { error: { code: 404, status: "NOT_FOUND", message: "Unknown route" } });
});

// ── 2. Live relay ───────────────────────────────────────────────────────────────────────────

const liveServer = new WebSocketServer({ noServer: true, maxPayload: MAX_LIVE_FRAME_BYTES });

server.on("upgrade", (req, socket, head) => {
  const path = (req.url || "").split("?")[0];
  if (path !== "/v1/live" || !keyMatches(req.headers["x-emo-key"])) {
    socket.write("HTTP/1.1 401 Unauthorized\r\nConnection: close\r\n\r\n");
    return socket.destroy();
  }
  liveServer.handleUpgrade(req, socket, head, (client) => relay(client));
});

// 1005/1006/1015 are reserved and can't be sent in a close frame.
function sendableCode(code) {
  return code >= 1000 && code < 5000 && ![1004, 1005, 1006, 1015].includes(code) ? code : 1011;
}

// Expands `setup.model` from a bare id to the project's resource name. Returns null for anything
// that isn't a setup message naming a gemini-* model: the first frame must be setup.
function rewriteSetup(text) {
  let msg;
  try {
    msg = JSON.parse(text);
  } catch {
    return null;
  }
  const model = msg && msg.setup && msg.setup.model;
  if (typeof model !== "string") return null;
  const id = model.replace(/^.*\/models\//, "").replace(/^models\//, "");
  if (!MODEL_ID.test(id)) return null;
  msg.setup.model = `projects/${PROJECT}/locations/${LIVE_LOCATION}/publishers/google/models/${id}`;
  return { text: JSON.stringify(msg), model: id };
}

async function relay(client) {
  const started = Date.now();
  const pending = [];
  let upstream = null;
  let model = "?";
  let sawSetup = false;
  let framesUp = 0;
  let framesDown = 0;

  const closeBoth = (code, reason) => {
    const c = sendableCode(code);
    const r = String(reason || "").slice(0, 120);
    if (client.readyState === WebSocket.OPEN) client.close(c, r);
    if (upstream && (upstream.readyState === WebSocket.OPEN || upstream.readyState === WebSocket.CONNECTING)) {
      upstream.close(c === 1011 ? 1000 : c, r);
    }
  };

  client.on("message", (data, isBinary) => {
    if (!sawSetup) {
      const rewritten = rewriteSetup(data.toString("utf8"));
      if (!rewritten) return closeBoth(1008, "First message must be setup with a gemini-* model");
      sawSetup = true;
      model = rewritten.model;
      data = rewritten.text;
      isBinary = false;
    }
    framesUp++;
    if (upstream && upstream.readyState === WebSocket.OPEN) upstream.send(data, { binary: isBinary });
    else pending.push([data, isBinary]);
  });
  client.on("close", (code, reason) => closeBoth(code, reason.toString()));
  client.on("error", (e) => console.error(`live client error: ${e.message}`));

  let token;
  try {
    token = await accessToken();
  } catch (e) {
    console.error(`live token failed: ${e.message}`);
    return closeBoth(1011, "Proxy could not authenticate");
  }
  if (client.readyState !== WebSocket.OPEN) return;

  const url = `wss://${LIVE_LOCATION}-aiplatform.googleapis.com/ws/google.cloud.aiplatform.v1.LlmBidiService/BidiGenerateContent`;
  upstream = new WebSocket(url, { headers: { authorization: `Bearer ${token}` }, maxPayload: MAX_LIVE_FRAME_BYTES });
  upstream.on("open", () => {
    for (const [data, isBinary] of pending.splice(0)) upstream.send(data, { binary: isBinary });
  });
  // Vertex sends its JSON in binary frames; forwarded as text so the app sees plain JSON.
  upstream.on("message", (data) => {
    framesDown++;
    if (client.readyState === WebSocket.OPEN) client.send(data.toString("utf8"));
  });
  upstream.on("close", (code, reason) => {
    console.log(
      `live ${model} closed ${code} ${reason.toString().slice(0, 200)} after ${Date.now() - started}ms ` +
        `(${framesUp} up, ${framesDown} down)`
    );
    closeBoth(code, reason.toString());
  });
  upstream.on("unexpected-response", (_req, res) => {
    console.error(`live upstream HTTP ${res.statusCode}`);
    closeBoth(1011, `Upstream HTTP ${res.statusCode}`);
  });
  upstream.on("error", (e) => {
    console.error(`live upstream error: ${e.message}`);
    closeBoth(1011, "Upstream failed");
  });
}

server.listen(PORT, () => console.log(`vertex-proxy on :${PORT}, ${PROJECT}/${LOCATION}, live in ${LIVE_LOCATION}`));
