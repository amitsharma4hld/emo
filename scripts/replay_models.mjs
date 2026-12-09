// Replays recorded driver lines through gemini-3.8-live or 3.5-flash-lite to compare latency,
// tool use and (lite) prompt-cache hits and cost.
//
// Usage: node scripts/replay_models.mjs <lite|live> <setup.json> <live_turns.csv> <out.json> [limit] [model]
//   setup.json      {"setup": <Live setup frame>, "preamble": "<optional session text>"}; the lite run
//                   uses setup.systemInstruction + setup.tools, and sends "preamble" (if present) as
//                   a first user turn, the way the app sends PersonaPrompt.session().
//   live_turns.csv  adb pull .../files/metrics/live_turns.csv from the phone
//   limit           only the first N sessions;  model  lite model name (default gemini-3.5-flash-lite)
// Needs `ws` from server/vertex-proxy/node_modules, and VERTEX_PROXY_URL / VERTEX_PROXY_KEY in
// local.properties (the key is never printed).
import fs from "node:fs";
import { createRequire } from "node:module";
const ROOT = new URL("..", import.meta.url).pathname;
const require = createRequire(ROOT + "server/vertex-proxy/");
const WebSocket = require("ws");
const props = Object.fromEntries(fs.readFileSync(ROOT + "local.properties","utf8")
  .split("\n").filter(l=>l.includes("=")).map(l=>[l.slice(0,l.indexOf("=")).trim(), l.slice(l.indexOf("=")+1).trim()]));
const BASE = props.VERTEX_PROXY_URL.replace(/\/$/,""), KEY = props.VERTEX_PROXY_KEY;
const [,, which, setupFile, csvFile, outFile, limitArg, liteModel="gemini-3.5-flash-lite"] = process.argv;
if (!["lite","live"].includes(which) || !setupFile || !csvFile || !outFile) {
  console.error("usage: node scripts/replay_models.mjs <lite|live> <setup.json> <live_turns.csv> <out.json> [limit] [model]");
  process.exit(2);
}
const setupDoc = JSON.parse(fs.readFileSync(setupFile, "utf8"));
const setup = setupDoc.setup, preamble = setupDoc.preamble;
const turnsCsv = fs.readFileSync(csvFile, "utf8");

function parseCsv(t){const rows=[];let r=[],f="",q=false;for(let i=0;i<t.length;i++){const c=t[i];
 if(q){if(c=='"'){if(t[i+1]=='"'){f+='"';i++}else q=false}else f+=c}
 else if(c=='"')q=true;else if(c==','){r.push(f);f=""}else if(c=='\n'){r.push(f);rows.push(r);r=[];f=""}else if(c!='\r')f+=c}
 if(f||r.length){r.push(f);rows.push(r)}const h=rows.shift();return rows.filter(x=>x.length==h.length).map(x=>Object.fromEntries(h.map((k,i)=>[k,x[i]])))}
const all = parseCsv(turnsCsv).sort((a,b)=>a.started_at.localeCompare(b.started_at));
const sessions = new Map();
for (const t of all) { if(!sessions.has(t.session_id)) sessions.set(t.session_id, []); sessions.get(t.session_id).push(t); }
let list = [...sessions.entries()].map(([id,ts])=>({id, turns: ts.filter(t=>t.user_text.trim())})).filter(s=>s.turns.length);
if (limitArg) list = list.slice(0, Number(limitArg));

function stub(name, args){
  const m = {currentSpeed:{speedKmh:32}, findNearby:{results:[{name:"Indian Oil, Sector 18",distanceKm:1.2},{name:"HP Petrol Pump, MG Road",distanceKm:2.4}]},
    estimateTrip:{distanceKm:14,minutes:38,traffic:"moderate"}, webSearch:{answer:"(search result summary)"}, describeCabin:{people:1,names:["Amit"]},
    readMessages:{messages:[]}, playMusic:{playing:String(args?.query||"music")}};
  return m[name] || {ok:true};
}

async function liteSession(s){
  const contents=preamble?[{role:"user",parts:[{text:preamble}]}]:[], out=[];
  for (const t of s.turns){
    contents.push({role:"user",parts:[{text:t.user_text}]});
    const rec={session:s.id,turn:t.turn,user:t.user_text,orig:t.emo_text,origTools:Number(t.tool_calls||0),calls:[],tools:[],reply:""};
    for (let round=0; round<4; round++){
      const body={systemInstruction:setup.systemInstruction,tools:setup.tools,contents,
        generationConfig:{thinkingConfig:{thinkingBudget:0},temperature:0.7,maxOutputTokens:300}};
      const t0=Date.now();
      const res=await fetch(`${BASE}/v1/models/${liteModel}:generateContent`,{method:"POST",headers:{"content-type":"application/json","x-emo-key":KEY},body:JSON.stringify(body)});
      const ms=Date.now()-t0; const j=await res.json();
      if(!res.ok){rec.error=JSON.stringify(j).slice(0,300);break}
      const u=j.usageMetadata||{}; rec.calls.push({ms,prompt:u.promptTokenCount||0,cached:u.cachedContentTokenCount||0,out:u.candidatesTokenCount||0,thoughts:u.thoughtsTokenCount||0,toolPrompt:u.toolUsePromptTokenCount||0});
      const parts=j.candidates?.[0]?.content?.parts||[]; contents.push({role:"model",parts});
      const fcs=parts.filter(p=>p.functionCall); rec.reply+=parts.filter(p=>p.text&&!p.thought).map(p=>p.text).join("");
      if(!fcs.length) break;
      rec.tools.push(...fcs.map(p=>p.functionCall.name));
      contents.push({role:"user",parts:fcs.map(p=>({functionResponse:{name:p.functionCall.name,response:stub(p.functionCall.name,p.functionCall.args)}}))});
    }
    out.push(rec);
  }
  return out;
}

function liveSession(s){
  return new Promise((resolve)=>{
    const out=[]; let i=-1, cur=null, t0=0, done=false;
    const ws=new WebSocket(`${BASE.replace(/^http/,"ws")}/v1/live`,{headers:{"x-emo-key":KEY}});
    const finish=()=>{if(done)return;done=true;try{ws.close()}catch{};resolve(out)};
    const timer=setTimeout(()=>{if(cur){cur.error="timeout";out.push(cur)}finish()}, 60000+s.turns.length*30000);
    const next=()=>{ i++; if(i>=s.turns.length){clearTimeout(timer);return finish()}
      const t=s.turns[i]; cur={session:s.id,turn:t.turn,user:t.user_text,orig:t.emo_text,origTools:Number(t.tool_calls||0),tools:[],reply:"",firstAudioMs:null,usage:[],audioBytes:0};
      const me=cur; setTimeout(()=>{ if(cur===me){ cur.error="turn timeout"; cur.totalMs=Date.now()-t0; out.push(cur); cur=null; next(); } }, 25000);
      t0=Date.now(); ws.send(JSON.stringify({clientContent:{turns:[{role:"user",parts:[{text:t.user_text}]}],turnComplete:true}})); };
    ws.on("open",()=>{const st={...setup}; delete st.sessionResumption; ws.send(JSON.stringify({setup:st}))});
    ws.on("message",(d)=>{ let m; try{m=JSON.parse(d.toString())}catch{return}
      if(m.setupComplete) return next();
      if(m.usageMetadata && cur) cur.usage.push(m.usageMetadata);
      if(m.toolCall && cur){ const fcs=m.toolCall.functionCalls||[]; cur.tools.push(...fcs.map(f=>f.name));
        ws.send(JSON.stringify({toolResponse:{functionResponses:fcs.map(f=>({id:f.id,name:f.name,response:stub(f.name,f.args)}))}})); }
      const sc=m.serverContent; if(!sc||!cur) return;
      for(const p of sc.modelTurn?.parts||[]) if(p.inlineData){ if(cur.firstAudioMs==null) cur.firstAudioMs=Date.now()-t0; cur.audioBytes+=Buffer.from(p.inlineData.data,"base64").length }
      if(sc.outputTranscription?.text) cur.reply+=sc.outputTranscription.text;
      if(sc.turnComplete){
        if(cur.tools.length && !cur.audioBytes && !cur.waited){ cur.waited=true; const me=cur;
          setTimeout(()=>{ if(cur===me){ cur.totalMs=Date.now()-t0; out.push(cur); cur=null; next(); } }, 6000); return; }
        cur.totalMs=Date.now()-t0; out.push(cur); cur=null; setTimeout(next,300); }
    });
    ws.on("close",(c,r)=>{ if(cur){cur.error=`closed ${c} ${r}`;out.push(cur);cur=null} clearTimeout(timer); finish() });
    ws.on("error",(e)=>{ if(cur){cur.error=String(e);out.push(cur);cur=null} });
  });
}

async function pool(items, n, fn){ const res=[]; let k=0; await Promise.all(Array.from({length:n},async()=>{while(k<items.length){const it=items[k++]; res.push(...await fn(it)); process.stderr.write(".")}})); return res; }
const res = await pool(list, which==="live"?3:4, which==="live"?liveSession:liteSession);
fs.writeFileSync(outFile, JSON.stringify(res,null,1));
console.error(`\n${which}: ${res.length} turns, ${res.filter(r=>r.error).length} errors`);
