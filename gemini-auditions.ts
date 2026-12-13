import { createHash, timingSafeEqual } from "node:crypto";

export const AUDITION_MODEL = "gemini-3.8-flash-tts";
export const AUDITION_VOICES = ["Achird", "Aoede", "Sulafat"] as const;
type Voice = (typeof AUDITION_VOICES)[number];
const PROBE = "Una semilla espera bajo tierra.";
export const AUDITION_TEXT = "Todo empieza con una semilla. Por fuera parece dormida, pero adentro ya está el embrión de una planta. Cuando recibe agua, la primera raíz encuentra su camino bajo tierra.";
export const AUDITION_ROOT = "/internal/gemini-tts-auditions";
const ENDPOINT = "https://generativelanguage.googleapis.com/v1beta/interactions";
const STYLE = "Español latinoamericano neutro. Narración cercana y conversacional, con curiosidad genuina, pausas naturales y énfasis moderado. Ritmo tranquilo y claro, cerca de 15 segundos para la lectura de prueba larga.";
const MAX_WINDOW = 60 * 60 * 1000;
const LIMIT_BYTES = 4 * 1024 * 1024;
type Fetch = typeof globalThis.fetch;
const nc = { "Cache-Control": "no-store", "X-Content-Type-Options": "nosniff" };
function json(value: unknown, status = 200) { return Response.json(value, { status, headers: nc }); }

async function cappedJson(res: Response) {
  const reader = res.body?.getReader();
  if (!reader) throw new Error("no_response_body");
  let n = 0;
  const chunks: Buffer[] = [];
  try {
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      n += value.byteLength;
      if (n > LIMIT_BYTES) { await reader.cancel(); throw new Error("oversize_response"); }
      chunks.push(Buffer.from(value));
    }
    return JSON.parse(Buffer.concat(chunks, n).toString("utf8")) as unknown;
  } finally { reader.releaseLock(); }
}

function wavHasSound(b: Buffer): boolean {
  if (b.length < 44 || b.toString("ascii", 0, 4) !== "RIFF" || b.toString("ascii", 8, 12) !== "WAVE") return false;
  const end = b.readUInt32LE(4) + 8;
  if (end > b.length || end < 44) return false;
  let pcm = false;
  for (let p = 12; p + 8 <= end;) {
    const chunk = b.toString("ascii", p, p + 4), size = b.readUInt32LE(p + 4), off = p + 8;
    if (off + size > end) return false;
    if (chunk === "fmt " && size >= 16) {
      const channels = b.readUInt16LE(off + 2), rate = b.readUInt32LE(off + 4);
      pcm = b.readUInt16LE(off) === 1 && channels === 1 && rate >= 8000 && rate <= 48000 && b.readUInt16LE(off + 14) === 16;
    }
    if (chunk === "data" && pcm && size >= 2400) {
      let active = 0;
      for (let i = off; i + 1 < off + size; i += 2) if (Math.abs(b.readInt16LE(i)) > 160) active++;
      return active >= 250;
    }
    p = off + size + (size & 1);
  }
  return false;
}

export async function synth(fetcher: Fetch, key: string, voice: string, sample: string, style = STYLE) {
  let response: Response;
  try {
    response = await fetcher(ENDPOINT, {
      method: "POST",
      headers: { "Content-Type": "application/json", "x-goog-api-key": key },
      redirect: "error",
      signal: AbortSignal.timeout(35000),
      body: JSON.stringify({
        model: AUDITION_MODEL, store: false, stream: false,
        input: [{ type: "user_input", content: [{
          type: "text", text: sample, annotations: [{ type: "speech_metadata", style }],
        }] }],
        response_format: { type: "audio" },
        generation_config: { speech_config: [{ voice }] },
      }),
    });
  } catch (e) {
    return { error: e instanceof Error && (e.name === "TimeoutError" || e.name === "AbortError") ? "gemini_timeout" : "gemini_connection_failed", http: null } as const;
  }
  if (!response.ok) {
    await response.body?.cancel().catch(() => {});
    return { error: "gemini_rejected_request", http: response.status } as const;
  }
  try {
    const body = await cappedJson(response) as { steps?: { type?: string; content?: { type?: string; data?: string }[] }[] };
    const audio = (body.steps ?? []).filter(s => s.type === "model_output").flatMap(s => s.content ?? []).filter(p => p.type === "audio").at(-1);
    if (!audio || typeof audio.data !== "string") return { error: "gemini_no_audio", http: response.status } as const;
    const wav = Buffer.from(audio.data, "base64");
    if (!wavHasSound(wav)) return { error: "gemini_invalid_or_silent_audio", http: response.status } as const;
    return { wav } as const;
  } catch {
    return { error: "gemini_invalid_response", http: response.status } as const;
  }
}

/** Disabled by default. Never log a request, secret, or upstream response. */
export function createGeminiAuditionHandler(
  env: NodeJS.ProcessEnv = process.env, fetcher: Fetch = globalThis.fetch, now = Date.now,
) {
  let attemptCount = 0, inFlight = false, verified = false;
  const cache = new Map<Voice, Buffer>();
  return async function audition(request: Request): Promise<Response> {
    const path = new URL(request.url).pathname;
    const end = Date.parse(env.GEMINI_TTS_TEST_EXPIRES_AT ?? "");
    const digest = env.GEMINI_TTS_TEST_TOKEN_SHA256 ?? "";
    const remaining = end - now();
    const token = /^Bearer ([A-Za-z0-9_-]{43})$/.exec(request.headers.get("authorization") ?? "")?.[1];
    if (request.method !== "POST" || !path.startsWith(AUDITION_ROOT + "/") ||
      !Number.isFinite(remaining) || remaining <= 0 || remaining > MAX_WINDOW ||
      !/^[0-9a-f]{64}$/i.test(digest) || !token ||
      !timingSafeEqual(Buffer.from(digest, "hex"), createHash("sha256").update(token).digest())) {
      return json({ error: "not_found" }, 404);
    }
    const tail = path.slice(AUDITION_ROOT.length + 1);
    const voice = AUDITION_VOICES.find(v => tail === "voice/" + v);
    const probe = tail === "probe";
    if (!probe && !voice) return json({ error: "not_found" }, 404);
    const key = env["GEMINI-API-KEY"]?.trim() || env.GEMINI_API_KEY?.trim();
    if (!key) return json({ error: "gemini_key_not_configured" }, 503);
    if (!probe && !verified) return json({ error: "successful_probe_required" }, 409);
    if (probe && verified) return json({ ok: true, model: AUDITION_MODEL });
    const respondWav = (wav: Buffer, v: Voice) => new Response(Uint8Array.from(wav), {
      headers: { ...nc, "Content-Type": "audio/wav", "Content-Disposition": 'attachment; filename="' + v + '.wav"',
        "X-Gemini-Model": AUDITION_MODEL, "X-Gemini-Voice": v },
    });
    if (voice && cache.has(voice)) return respondWav(cache.get(voice)!, voice);
    if (inFlight) return json({ error: "one_request_at_a_time" }, 409);
    if (attemptCount >= 4) return json({ error: "one_probe_and_three_samples_budget" }, 429);
    attemptCount++; inFlight = true;
    try {
      const result = await synth(fetcher, key, voice ?? AUDITION_VOICES[0], probe ? PROBE : AUDITION_TEXT);
      if (!result.wav) return json({ error: result.error, geminiHttp: result.http, model: AUDITION_MODEL }, 502);
      if (probe) { verified = true; return json({ ok: true, model: AUDITION_MODEL }); }
      cache.set(voice!, result.wav);
      return respondWav(result.wav, voice!);
    } finally { inFlight = false; }
  };
}
