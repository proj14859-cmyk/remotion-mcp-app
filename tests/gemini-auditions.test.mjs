import { test } from "node:test";
import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { AUDITION_ROOT, AUDITION_MODEL, AUDITION_TEXT, AUDITION_VOICES, createGeminiAuditionHandler } from "../gemini-auditions.ts";
const envKey = "test-not-a-live-key";
const token = "T".repeat(43);
const now = Date.parse("2030-01-01T00:00:00Z");
const config = Object.freeze({
  "GEMINI-API-KEY": envKey,
  GEMINI_TTS_TEST_TOKEN_SHA256: createHash("sha256").update(token).digest("hex"),
  GEMINI_TTS_TEST_EXPIRES_AT: new Date(now + 900000).toISOString(),
});
const req = (path, auth = token, method = "POST") => new Request("https://test.invalid" + AUDITION_ROOT + "/" + path, { method, headers: { Authorization: "Bearer " + auth } });
function audio() {
  const n=4800, b=Buffer.alloc(44+n*2);
  b.write("RIFF"); b.writeUInt32LE(b.length-8,4); b.write("WAVEfmt ",8); b.writeUInt32LE(16,16);
  b.writeUInt16LE(1,20); b.writeUInt16LE(1,22); b.writeUInt32LE(24000,24); b.writeUInt32LE(48000,28);
  b.writeUInt16LE(2,32); b.writeUInt16LE(16,34); b.write("data",36); b.writeUInt32LE(n*2,40);
  for(let j=0;j<n;j++) b.writeInt16LE(Math.trunc(1900*Math.sin(j*.09)),44+j*2);
  return b;
}
const good = () => Response.json({steps:[{type:"model_output",content:[{type:"audio",data:audio().toString("base64")}]}]});
test("disabled, expired and unauthorized requests never reach Gemini", async () => {
  let hits=0;
  const f=async()=>{hits++;return good();};
  for(const h of [
    createGeminiAuditionHandler({},f,()=>now),
    createGeminiAuditionHandler(config,f,()=>now+1000000),
    createGeminiAuditionHandler(config,f,()=>now-3600001),
  ]) assert.equal((await h(req("probe"))).status,404);
  const h=createGeminiAuditionHandler(config,f,()=>now);
  assert.equal((await h(req("probe","x".repeat(43)))).status,404);
  assert.equal((await h(req("probe",token,"GET"))).status,404);
  assert.equal((await h(req("voice/Unknown"))).status,404);
  assert.equal((await h(req("voice/Achird"))).status,409);
  assert.equal(hits,0);
});
test("probe really requires audible audio; post-probe exactly three fixed auditions", async () => {
  const seen=[];
  const f=async (url,opts)=>{
    assert.equal(url,"https://generativelanguage.googleapis.com/v1beta/interactions");
    assert.equal(opts.headers["x-goog-api-key"],envKey);
    assert.equal(opts.redirect,"error");
    assert.ok(opts.signal instanceof AbortSignal);
    const p=JSON.parse(opts.body); assert.equal(p.model,AUDITION_MODEL); assert.equal(p.store,false); assert.equal(p.response_format.type,"audio");
    seen.push(p);return good();
  };
  const h=createGeminiAuditionHandler(config,f,()=>now);
  assert.deepEqual(await (await h(req("probe"))).json(),{ok:true,model:AUDITION_MODEL});
  for(const v of AUDITION_VOICES){
    const r=await h(req("voice/"+v));assert.equal(r.status,200);assert.equal(r.headers.get("content-type"),"audio/wav");assert.equal(r.headers.get("cache-control"),"no-store");
    assert.equal(r.headers.get("x-gemini-voice"),v);assert.deepEqual(Buffer.from(await r.arrayBuffer()),audio());
  }
  assert.equal((await h(req("voice/Achird"))).status,200);
  assert.equal(seen.length,4);
  assert.deepEqual(seen.slice(1).map(x=>x.generation_config.speech_config[0].voice),AUDITION_VOICES);
  assert.ok(seen.slice(1).every(x=>x.input[0].content[0].text===AUDITION_TEXT));
});
test("provider failures are redacted and never switch providers; bounded requests", async () => {
  let hits=0;
  const h=createGeminiAuditionHandler(config,async()=>{
    hits++;return new Response(JSON.stringify({error:envKey}),{status:403});
  },()=>now);
  for(let i=0;i<4;i++){
    const r=await h(req("probe"));assert.equal(r.status,502);
    const b=await r.text();assert.ok(!b.includes(envKey));assert.equal(JSON.parse(b).geminiHttp,403);
  }
  assert.equal((await h(req("probe"))).status,429);assert.equal(hits,4);
});
test("text without WAV or silent WAV cannot unlock the auditions", async()=>{
  for(const f of [async()=>Response.json({steps:[]}),async()=>{
    const b=audio();b.fill(0,44);
    return Response.json({steps:[{type:"model_output",content:[{type:"audio",data:b.toString("base64")}]}]});
  }]) {
    const h=createGeminiAuditionHandler(config,f,()=>now);
    assert.equal((await h(req("probe"))).status,502);
    assert.equal((await h(req("voice/Achird"))).status,409);
  }
});
