import { createHash, timingSafeEqual } from "node:crypto";
import { AUDITION_MODEL, synth } from "./gemini-auditions.js";

export const VOICEOVER_ROOT = "/internal/gemini-voiceover";
const VOICES = new Set(["Achird", "Aoede", "Sulafat", "Charon", "Orus", "Rasalgethi", "Kore", "Fenrir", "Iapetus", "Schedar"]);
const TONES = {
  documentary: "Documental conversacional, cercano, con interés y precisión; sin dramatismo exagerado.",
  opening: "Curiosidad inmediata. Primera frase clara, pausa breve. Mantén interés sin sonar a anuncio.",
  solemn: "Contención y respeto. Baja levemente la intensidad, deja respirar las frases, sin dramatizar ni susurrar.",
  suspense: "Tensión gradual con pausas limpias, sin sobreactuar; mantén consonantes nítidas.",
  bright: "Cercana y con energía moderada, como contando un descubrimiento; sin impostar.",
  reflective: "Reflexión tranquila y cálida. Separa con pausas breves las ideas; deja respirar la última frase.",
} as const;
const HEADERS = { "Cache-Control": "no-store", "X-Content-Type-Options": "nosniff" };
const MAX_BODY = 4096, MAX_TEXT = 1250, DAY = 86_400_000;
const error = (status: number, value: string) => Response.json({ error: value }, { status, headers: HEADERS });
async function readBody(req: Request) {
  const reader = req.body?.getReader();
  if (!reader) throw new Error("no_body");
  let n = 0; const chunks: Buffer[] = [];
  try {
    for (;;) {
      const next = await reader.read();
      if (next.done) break;
      n += next.value.byteLength;
      if (n > MAX_BODY) { await reader.cancel(); throw new Error("oversize"); }
      chunks.push(Buffer.from(next.value));
    }
    return JSON.parse(Buffer.concat(chunks, n).toString("utf8")) as Record<string, unknown>;
  } finally { reader.releaseLock(); }
}
export function createVoiceoverHandler(env: NodeJS.ProcessEnv = process.env, fetcher = globalThis.fetch, now = Date.now) {
  let busy = false, times: number[] = [];
  return async (req: Request) => {
    const token = /^Bearer ([a-zA-Z0-9_-]{43})$/.exec(req.headers.get("authorization") ?? "")?.[1];
    const hash = env.GEMINI_VOICEOVER_TOKEN_SHA256 ?? "";
    if (new URL(req.url).pathname !== VOICEOVER_ROOT || req.method !== "POST" || !token ||
        !/^[a-f0-9]{64}$/i.test(hash) || !timingSafeEqual(Buffer.from(hash, "hex"), createHash("sha256").update(token).digest())) {
      return error(404, "not_found");
    }
    const apiKey = env.GEMINI_API_KEY?.trim() || env["GEMINI-API-KEY"]?.trim();
    if (!apiKey) return error(503, "gemini_key_not_configured");
    if (!/^application\/json(?:\s*;|$)/i.test(req.headers.get("content-type") ?? "")) return error(415, "expected_json");
    if (Number(req.headers.get("content-length") ?? 0) > MAX_BODY) return error(413, "body_too_large");
    let input: Record<string, unknown>;
    try { input = await readBody(req); } catch { return error(400, "invalid_json_or_size"); }
    if (!input || Array.isArray(input) || typeof input !== "object" ||
        Object.keys(input).some(k => !["text", "voice", "tone"].includes(k))) return error(400, "invalid_request");
    const { text, voice, tone } = input;
    if (typeof text !== "string" || !text.trim() || text.length > MAX_TEXT ||
        typeof voice !== "string" || !VOICES.has(voice) ||
        typeof tone !== "string" || !Object.hasOwn(TONES, tone)) return error(400, "invalid_text_voice_or_tone");
    if (busy) return error(409, "one_request_at_a_time");
    const t = now(); times = times.filter(v => t - v < DAY);
    if (times.length >= 36) return error(429, "daily_process_limit");
    if (times.length && t - times[times.length - 1]! < 850) return error(429, "slow_down");
    times.push(t);
    busy = true;
    try {
      const style = "Español latinoamericano neutro. Mantén el mismo timbre y un ritmo natural, aproximadamente 148 palabras por minuto. Lee exactamente el texto, incluyendo fechas, sin agregar palabras. " + TONES[tone as keyof typeof TONES];
      const result = await synth(fetcher, apiKey, voice, text.trim(), style);
      if (!result.wav) return Response.json({ error: result.error, geminiHttp: result.http, model: AUDITION_MODEL }, { status: 502, headers: HEADERS });
      return new Response(Uint8Array.from(result.wav), { headers: { ...HEADERS, "Content-Type": "audio/wav", "X-Gemini-Voice": voice, "X-Gemini-Model": AUDITION_MODEL } });
    } finally { busy = false; }
  };
}
