import { createHash,timingSafeEqual } from "node:crypto";
export const VOICE_CHOICE_ROOT="/internal/voice-choice-free";
const until=Date.parse("2026-12-14T03:35:00Z");
const model="s3-pro-free";
const ids={A:"ec0718028a2445fb9be8e8bfb56a0150",B:"3cd43259940f417bad9e7ad63a2f6ed3",C:"fb9d5855f185451983404deb10788ad4"} as const;
const noStore={"Cache-Control":"no-store","X-Content-Type-Options":"nosniff"};
const e=(status:number,error:string,fishHttp?:number)=>Response.json({error,fishHttp},{status,headers:noStore});
const sha=(v:string)=>createHash("sha256").update(v).digest("hex");
const sampleDigest="dff09b73baaa169076f42184bb317038aa6944a8c84479ecad625e32e66ccd75";
export function createVoiceChoice(env:NodeJS.ProcessEnv=process.env,fetcher=globalThis.fetch){
 let busy=false,attempts=0;
 const cache=new Map<string,Buffer>();
 return async (r:Request)=>{
  const path=new URL(r.url).pathname;
  const code=path.slice(VOICE_CHOICE_ROOT.length+1) as keyof typeof ids;
  const token=/^Bearer ([A-Za-z0-9_-]{43})$/.exec(r.headers.get("authorization")??"")?.[1], hash=env.GEMINI_VOICEOVER_TOKEN_SHA256??"";
  if(Date.now()>=until||!token||r.method!=="POST"||!path.startsWith(VOICE_CHOICE_ROOT+"/")||!Object.hasOwn(ids,code)||
   !/^[a-f0-9]{64}$/i.test(hash)||!timingSafeEqual(Buffer.from(hash,"hex"),Buffer.from(sha(token),"hex")))return e(404,"not_found");
  const key=env.FISH_API_KEY?.trim();
  if(!key)return e(503,"fish_key_not_configured");
  const u=r.body?.getReader();if(!u)return e(400,"sample_required");
  const chunks:Buffer[]=[];let n=0;
  try{for(;;){const j=await u.read();if(j.done)break; n+=j.value.length;if(n>240){await u.cancel();return e(413,"sample_too_large");}chunks.push(Buffer.from(j.value));}}finally{u.releaseLock();}
  const sample=Buffer.concat(chunks,n).toString("utf8").trim();
  if(sha(sample)!==sampleDigest)return e(400,"invalid_sample");
  const respond=(b:Buffer)=>new Response(Uint8Array.from(b),{headers:{...noStore,"Content-Type":"audio/mpeg","X-Fish-Model":model,"X-Fish-Choice":code}});
  const old=cache.get(code);if(old)return respond(old);
  if(busy)return e(409,"one_request_at_a_time");if(attempts>=6)return e(429,"trial_limit");
  attempts++;busy=true;
  try{
   const res=await fetcher("https://api.fish.audio/v1/tts",{method:"POST",redirect:"error",signal:AbortSignal.timeout(55000),
    headers:{Authorization:"Bearer "+key,"Content-Type":"application/json",model},
    body:JSON.stringify({text:"[warm, curious, brisk] "+sample,reference_id:ids[code],format:"mp3",language:"es-MX"})});
   if(!res.ok){await res.body?.cancel().catch(()=>{});return e(502,"fish_rejected_request",res.status);}
   const rr=res.body?.getReader();if(!rr)return e(502,"no_audio");
   let m=0; const audio:Buffer[]=[];
   try{for(;;){const pr=await rr.read();if(pr.done)break;m+=pr.value.length;if(m>550000){await rr.cancel();return e(502,"audio_too_large");}audio.push(Buffer.from(pr.value));}}finally{rr.releaseLock();}
   const b=Buffer.concat(audio,m);
   if(m<1500||!(b.toString("ascii",0,3)==="ID3"||(b[0]===0xff&&(b[1]!&0xe0)===0xe0)))return e(502,"invalid_audio");
   cache.set(code,b);return respond(b);
  }catch{return e(502,"fish_connection_or_timeout");}finally{busy=false;}
 };
}
