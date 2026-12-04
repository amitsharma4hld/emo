// EmoPal's Vertex AI proxy. The app sends exactly what it would send to Vertex
// (`POST /v1/models/<model>:generateContent`, Gemini JSON body) plus an `x-emo-key` header; this
// forwards it to the project's Vertex endpoint as the Cloud Run service's own identity, so no
// Google credential ever ships in the APK. Deliberately narrow: one route, gemini-* models only,
// a body cap — a leaked app key can spend Gemini quota, nothing else, and rotating it is one
// redeploy. No dependencies; Node 20's fetch is enough.

const http = require("node:http");
const crypto = require("node:crypto");

const PORT = Number(process.env.PORT || 8080);
const PROJECT = process.env.GOOGLE_CLOUD_PROJECT;
const LOCATION = process.env.VERTEX_LOCATION || "global";
const APP_KEY = process.env.EMO_APP_KEY || "";
const MAX_BODY_BYTES = 12 * 1024 * 1024; // camera frames go through generateWithImage
const ROUTE = /^\/v1\/models\/(gemini-[A-Za-z0-9.\-]+):generateContent$/;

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

http
  .createServer(async (req, res) => {
    const started = Date.now();
    const match = req.method === "POST" && ROUTE.exec(req.url || "");
    if (!match) return send(res, 404, { error: { code: 404, status: "NOT_FOUND", message: "Unknown route" } });
    if (!keyMatches(req.headers["x-emo-key"])) {
      return send(res, 401, { error: { code: 401, status: "UNAUTHENTICATED", message: "Bad app key" } });
    }

    const chunks = [];
    let size = 0;
    for await (const chunk of req) {
      size += chunk.length;
      if (size > MAX_BODY_BYTES) {
        return send(res, 413, { error: { code: 413, status: "INVALID_ARGUMENT", message: "Body too large" } });
      }
      chunks.push(chunk);
    }

    const model = match[1];
    const host = LOCATION === "global" ? "aiplatform.googleapis.com" : `${LOCATION}-aiplatform.googleapis.com`;
    const url = `https://${host}/v1beta1/projects/${PROJECT}/locations/${LOCATION}/publishers/google/models/${model}:generateContent`;
    try {
      const upstream = await fetch(url, {
        method: "POST",
        headers: { authorization: `Bearer ${await accessToken()}`, "content-type": "application/json" },
        body: Buffer.concat(chunks),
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
  })
  .listen(PORT, () => console.log(`vertex-proxy on :${PORT}, ${PROJECT}/${LOCATION}`));
