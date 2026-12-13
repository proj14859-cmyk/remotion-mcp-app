import { createHash, timingSafeEqual } from "node:crypto";
export const FISH_PROBE_ROOT = "/internal/fish-tts-probe";
export const FISH_PROBE_MODEL = "s3-pro-free";
const MAX = 1024 * 1024;
const noStore = { "Cache-Control": "no-store", "X-Content-Type-Options": "nosniff" };
function json(err: string, status: number, fishHttp?: number) {
  return Response.json({ error: err, fishHttp, model: FISH_PROBE_MODEL }, { status, headers: noStore });
}
const EXAMPLE = "[curious] Abre el mapa. Una historia puede empezar a miles de kilómetros de donde esperabas. [pause] Lo interesante es descubrir cómo se conectan los hechos.";
export function createFishProbe(env: NodeJS.ProcessEnv = process.env, fetcher = globalThis.fetch) {
  let busy = false, attempts = 0, cached: Buffer | undefined;
  return async (req: Request) => {
    const token = /^Bearer ([A-Za-z0-9_-]{43})$/.exec(req.headers.get("authorization") ?? "")?.[1];
    const hash = env.GEMINI_VOICEOVER_TOKEN_SHA256 ?? "";
    if (!token || req.method !== "POST" || new URL(req.url).pathname !== FISH_PROBE_ROOT ||
        !/^[0-9a-f]{64}$/i.test(hash) || !timingSafeEqual(Buffer.from(hash, "hex"), createHash("sha256").update(token).digest())) {
      return json("not_found", 404);
    }
    const key = env.FISH_API_KEY?.trim();
    if (!key) return json("fish_key_not_configured", 503);
    const wav = (b: Buffer) => new Response(Uint8Array.from(b), { headers: { ...noStore, "Content-Type": "audio/wav", "X-Fish-Model": FISH_PROBE_MODEL } });
    if (cached) return wav(cached);
    if (busy) return json("one_request_at_a_time", 409);
    if (attempts >= 2) return json("probe_limit", 429);
    attempts++; busy = true;
    try {
      const res = await fetcher("https://api.fish.audio/v1/tts", {
        method: "POST", redirect: "error", signal: AbortSignal.timeout(55_000),
        headers: { Authorization: "Bearer " + key, "Content-Type": "application/json", model: FISH_PROBE_MODEL },
        body: JSON.stringify({ text: EXAMPLE, format: "wav" }),
      });
      if (!res.ok) { await res.body?.cancel().catch(() => {}); return json("fish_rejected_request", 502, res.status); }
      const r = res.body?.getReader();
      if (!r) return json("fish_no_audio", 502, res.status);
      const chunks: Buffer[] = [];
      let n = 0;
      try {
        for (;;) {
          const { value, done } = await r.read();
          if (done) break;
          n += value.byteLength;
          if (n > MAX) { await r.cancel(); return json("fish_audio_too_large", 502, res.status); }
          chunks.push(Buffer.from(value));
        }
      } finally { r.releaseLock(); }
      const out = Buffer.concat(chunks, n);
      if (n < 1000 || out.toString("ascii",0,4) !== "RIFF" || out.toString("ascii",8,12) !== "WAVE") return json("fish_invalid_wav", 502, res.status);
      cached = out;
      return wav(out);
    } catch {
      return json("fish_connection_or_timeout", 502);
    } finally { busy = false; }
  };
}
