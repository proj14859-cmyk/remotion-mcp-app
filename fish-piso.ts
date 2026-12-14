import { createHash,timingSafeEqual } from "node:crypto";
import { PISO_SCRIPT } from "./fish-piso-script.js";
export const PISO_ROOT="/internal/fish-piso30";
const until=Date.parse("2026-12-14T00:47:00Z");
const headers={"Cache-Control":"no-store","X-Content-Type-Options":"nosniff"};
const e=(status:number,error:string,fishHttp?:number)=>Response.json({error,fishHttp,model:"s3-pro-free"},{status,headers});
export function createPisoVoice(env:NodeJS.ProcessEnv=process.env, fetcher=globalThis.fetch){
 const saved=new Map<string,Buffer>();
 let inflight=false,calls=0;
 return async (req:Request)=>{
  const p=new URL(req.url).pathname;
  const id=p.slice(PISO_ROOT.length+1);
  const secret=/^Bearer ([A-Za-z0-9_-]{43})$/.exec(req.headers.get("authorization")??"")?.[1];
  const hash=env.GEMINI_VOICEOVER_TOKEN_SHA256??"";
  if(Date.now()>=until|| req.method!=="POST" || !p.startsWith(PISO_ROOT+"/") || !Object.hasOwn(PISO_SCRIPT,id) ||
     !secret||!/^[a-f0-9]{64}$/i.test(hash)||!timingSafeEqual(Buffer.from(hash,"hex"),createHash("sha256").update(secret).digest()))return e(404,"not_found");
  const key=env.FISH_API_KEY?.trim();
  if(!key)return e(503,"fish_key_not_configured");
  const audio=(b:Buffer)=>new Response(Uint8Array.from(b),{headers:{...headers,"Content-Type":"audio/mpeg","X-Fish-Model":"s3-pro-free","X-Fish-Take":id}});
  const old=saved.get(id); if(old)return audio(old);
  if(inflight)return e(409,"one_request_at_a_time");
  if(calls>=10)return e(429,"trial_budget");
  inflight=true;calls++;
  try{
   const res=await fetcher("https://api.fish.audio/v1/tts",{method:"POST",redirect:"error",signal:AbortSignal.timeout(60000),
    headers:{Authorization:"Bearer "+key,"Content-Type":"application/json",model:"s3-pro-free"},
    body:JSON.stringify({...PISO_SCRIPT[id],format:"mp3",language:"es-MX"})});
   if(!res.ok){await res.body?.cancel().catch(()=>{});return e(502,"fish_rejected_request",res.status);}
   const reader=res.body?.getReader();if(!reader)return e(502,"fish_no_audio");
   const chunks:Buffer[]=[];let len=0;
   try{
    for(;;){const {value,done}=await reader.read();if(done)break;len+=value.length;if(len>2000000){await reader.cancel();return e(502,"audio_too_large");}chunks.push(Buffer.from(value));}
   }finally{reader.releaseLock();}
   const b=Buffer.concat(chunks,len);if(len<4000 || !(b.toString("ascii",0,3)==="ID3"||(b[0]===0xff&&(b[1]!&0xe0)===0xe0)))return e(502,"fish_invalid_audio");
   saved.set(id,b);return audio(b);
  }catch{return e(502,"fish_timeout_or_connection");}finally{inflight=false;}
 };
}
