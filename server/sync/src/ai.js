// IA de JOX3 TV. La app nunca habla con la IA directamente: pregunta aquí y este servidor
// decide cuál usar:
//   1. Gemini (Google), si está el secreto GEMINI_KEY (viene de GEMINI_API_KEY en GitHub).
//      El modelo se elige solo: el Flash más nuevo disponible (o GEMINI_MODEL si se fija).
//   2. Si Gemini falla o se acaba el cupo del día: Workers AI de Cloudflare (sin claves).
// Para usar otra (Gemini, OpenAI, OpenRouter…) basta con poner estos secretos en el Worker,
// sin actualizar la app:
//   AI_URL   = https://…/v1/chat/completions   (cualquier API compatible con OpenAI;
//              Gemini: https://generativelanguage.googleapis.com/v1beta/openai/chat/completions)
//   AI_KEY   = la clave
//   AI_MODEL = el modelo (p. ej. gemini-2.0-flash)
//
// POST /v1/ai/search { q, now }            → qué quiere ver la persona (plan de búsqueda).
// POST /v1/ai/epg    { items:[{n, c:[…]}] } → para cada canal, cuál guía de la lista es la suya.
// Lo que se resuelve se guarda (tabla ai_cache) y sirve para todos.

const MODEL = "@cf/meta/llama-3.3-70b-instruct-fp8-fast";
const SEARCH_TTL = 6 * 3600 * 1000;
const EPG_TTL = 30 * 24 * 3600 * 1000;

const json = (obj, status = 200) =>
  new Response(JSON.stringify(obj), {
    status,
    headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" },
  });

const GEMINI_BASE = "https://generativelanguage.googleapis.com/v1beta";
let geminiModelMem = null;
/** Modelos que acaban de fallar (saturados o sin cupo): se saltan por 10 minutos. */
const geminiSkip = new Map();

/**
 * Modelos de Gemini a probar, en orden: los Flash más nuevos y, al final, un Flash-Lite
 * (cuando el más nuevo está saturado, responde el siguiente). Se consulta la lista una vez al día.
 */
async function geminiModels(env) {
  if (env.GEMINI_MODEL) return [env.GEMINI_MODEL];
  if (geminiModelMem && Date.now() - geminiModelMem.ts < 6 * 3600 * 1000) return geminiModelMem.list;
  const cached = await cacheGet(env, "gemini|models2", 24 * 3600 * 1000).catch(() => null);
  if (cached?.list?.length) { geminiModelMem = { list: cached.list, ts: Date.now() }; return cached.list; }
  const r = await fetch(`${GEMINI_BASE}/models?pageSize=200&key=${env.GEMINI_KEY}`);
  if (!r.ok) throw new Error("gemini modelos " + r.status);
  const o = await r.json();
  const ver = (n) => (n.match(/gemini-(\d+(?:\.\d+)?)/) || [0, "0"])[1] * 1;
  const all = (o.models || [])
    .filter((m) => (m.supportedGenerationMethods || []).includes("generateContent"))
    .map((m) => String(m.name || "").replace(/^models\//, ""))
    .filter((n) => /^gemini-[\d.]+-flash/.test(n) && !/image|tts|audio|live|thinking|exp|embedding/.test(n));
  const order = (list) => {
    const stable = list.filter((n) => !/preview/.test(n));
    return [...stable, ...list.filter((n) => /preview/.test(n))]
      .sort((a, b) => ver(b) - ver(a) || /preview/.test(a) - /preview/.test(b) || a.length - b.length);
  };
  const flash = order(all.filter((n) => !/lite/.test(n)));
  const lite = order(all.filter((n) => /lite/.test(n)));
  const list = [...new Set([...flash.slice(0, 5), ...lite.slice(0, 2)])];
  if (!list.length) list.push("gemini-2.5-flash");
  geminiModelMem = { list, ts: Date.now() };
  await cachePut(env, "gemini|models2", { list }).catch(() => {});
  return list;
}

/** Pregunta a una API compatible con OpenAI (Gemini u otra) y devuelve el texto. */
async function askOpenAi(url, key, model, messages, maxTokens, extra = {}) {
  const r = await fetch(url, {
    method: "POST",
    headers: { "content-type": "application/json", authorization: "Bearer " + key },
    body: JSON.stringify({ model, messages, temperature: 0.1, max_tokens: maxTokens, response_format: { type: "json_object" }, ...extra }),
  });
  if (!r.ok) throw new Error("ia " + r.status + " " + (await r.text()).slice(0, 200));
  const o = await r.json();
  return o.choices?.[0]?.message?.content || "";
}

/** Quién respondió la última pregunta (para las pruebas). */
export let lastVia = "";
let lastGeminiError = "";

/** GET /v1/ai/status: si Gemini está configurado, qué modelo usa y el último error (sin la clave). */
export async function aiStatus(env, url) {
  let models = [];
  if (env.GEMINI_KEY) { try { models = await geminiModels(env); } catch (e) { lastGeminiError = String(e).slice(0, 300); } }
  const today = await cacheGet(env, "t|diag", 30 * 24 * 3600 * 1000).catch(() => null);
  return json({ gemini: !!env.GEMINI_KEY, models, today, lastVia, lastError: lastGeminiError.replaceAll(env.GEMINI_KEY || "\u0000", "***") });
}

/** Pregunta a la IA y devuelve el JSON que respondió (o lanza error). */
async function ask(env, system, user, maxTokens = 600, lite = false) {
  const messages = [
    { role: "system", content: system },
    { role: "user", content: user },
  ];
  // 1. Gemini (si hay clave). Si falla, sigue con la de Cloudflare.
  if (env.GEMINI_KEY) {
    let models = [];
    try { models = await geminiModels(env); } catch (e) { lastGeminiError = String(e).slice(0, 300); }
    const now = Date.now();
    // Texto (búsqueda, guía, lo mejor de hoy…): primero Flash-Lite (500 al día por modelo en el plan
    // gratis). Imagen o audio: primero Flash (mejor para ver y escuchar, pero solo 20 al día por modelo).
    const isLite = (m) => /lite/.test(m);
    const ordered = typeof user === "string" || lite
      ? [...models.filter(isLite), ...models.filter((m) => !isLite(m))]
      : [...models.filter((m) => !isLite(m)), ...models.filter(isLite)];
    const usable = ordered.filter((m) => !(geminiSkip.get(m) > now));
    for (const model of usable.length ? usable : ordered) {
      try {
        // Los modelos que "piensan" gastan tokens pensando: margen extra y pensamiento bajo
        const text = await askOpenAi(`${GEMINI_BASE}/openai/chat/completions`, env.GEMINI_KEY, model, messages,
          maxTokens + 1500, { reasoning_effort: "low" });
        const out = parseJson(text);
        lastVia = "gemini:" + model;
        return out;
      } catch (e) {
        // Saturado o sin cupo (503/429): el siguiente modelo. Otro error: también, por si acaso.
        lastGeminiError = model + ": " + String(e).slice(0, 300);
        // Sin cupo (429): se salta 1 hora (el cupo del día no vuelve antes). Saturado u otro error: 10 min.
        geminiSkip.set(model, Date.now() + (/ 429 /.test(String(e)) ? 60 : 10) * 60 * 1000);
        console.log("Gemini falló:", lastGeminiError);
      }
    }
  }
  // Con imagen solo sirve Gemini (o la API configurada); la de Cloudflare no ve imágenes aquí
  if (typeof user !== "string" && !(env.AI_URL && env.AI_KEY)) throw new Error("sin visión");
  let text;
  if (env.AI_URL && env.AI_KEY) {
    const r = await fetch(env.AI_URL, {
      method: "POST",
      headers: { "content-type": "application/json", authorization: "Bearer " + env.AI_KEY },
      body: JSON.stringify({
        model: env.AI_MODEL || "gemini-2.0-flash",
        messages,
        temperature: 0.1,
        max_tokens: maxTokens,
        response_format: { type: "json_object" },
      }),
    });
    if (!r.ok) throw new Error("ia " + r.status);
    const o = await r.json();
    text = o.choices?.[0]?.message?.content || "";
    lastVia = "otra:" + (env.AI_MODEL || "");
  } else {
    if (!env.AI) throw new Error("sin ia");
    const o = await env.AI.run(MODEL, { messages, temperature: 0.1, max_tokens: maxTokens });
    text = typeof o.response === "string" ? o.response : JSON.stringify(o.response || "");
    lastVia = "cloudflare";
  }
  return parseJson(text);
}

/** El primer objeto JSON del texto (los modelos a veces agregan algo antes o después). */
export function parseJson(text) {
  const s = String(text || "");
  const a = s.indexOf("{");
  const b = s.lastIndexOf("}");
  if (a < 0 || b <= a) throw new Error("sin json");
  return JSON.parse(s.slice(a, b + 1));
}

async function cacheGet(env, k, ttl) {
  const row = await env.DB.prepare("SELECT v, ts FROM ai_cache WHERE k = ?").bind(k).first();
  if (!row || Date.now() - row.ts > ttl) return null;
  try { return JSON.parse(row.v); } catch { return null; }
}

async function cachePut(env, k, v) {
  await env.DB.prepare("INSERT OR REPLACE INTO ai_cache (k, v, ts) VALUES (?, ?, ?)")
    .bind(k, JSON.stringify(v), Date.now()).run();
}

export const norm = (s) =>
  String(s || "").toLowerCase().normalize("NFD").replace(/\p{M}+/gu, "").replace(/[^a-z0-9+ ]+/g, " ").replace(/\s+/g, " ").trim();

const str = (v, max = 60) => String(v ?? "").trim().slice(0, max);
const list = (v, n, max = 60) => (Array.isArray(v) ? v : []).map((x) => str(x, max)).filter(Boolean).slice(0, n);

// ── Búsqueda ──

const SEARCH_PROMPT = `Eres el buscador de una app de TV por internet (IPTV) en Latinoamérica (sobre todo Colombia).
La persona dijo o escribió lo que quiere ver. Responde SOLO con un objeto JSON con estas claves:
- "kind": "event" si busca un partido, pelea, carrera o evento en vivo; "channel" si nombra un canal;
  "title" si busca una película o serie concreta; "browse" si pide un tipo de contenido (género, actor, época, para niños…);
  "plain" si no se entiende.
- "terms": palabras clave para buscar en nombres de canales y en la guía de programación: equipos, ligas, luchadores,
  canales o títulos, sin artículos ni verbos. Equipos con su nombre corto habitual (ej. "millonarios", "nacional",
  "real madrid"). Máximo 6.
- "titles": si kind es "title" o "browse", hasta 12 títulos reales de películas o series que encajen, con el nombre
  como se conocen en Latinoamérica (y el original si es distinto). Si no, lista vacía.
- "type": "movie", "series", "live" o "any".
- "say": una frase corta en español para mostrar, p. ej. "Partidos de Millonarios en la guía".
No expliques nada fuera del JSON.`;

export async function aiSearch(req, env) {
  let body;
  try { body = await req.json(); } catch { return json({ error: "json inválido" }, 400); }
  const q = str(body.q, 200);
  if (q.length < 2) return json({ error: "falta q" }, 400);
  const key = "s|" + norm(q);
  const hit = await cacheGet(env, key, SEARCH_TTL);
  if (hit) return json({ ok: true, cached: true, ...hit });
  let plan;
  try {
    const now = str(body.now, 60);
    const o = await ask(env, SEARCH_PROMPT, (now ? `Ahora es ${now}.\n` : "") + `Pedido: ${q}`);
    const kinds = ["event", "channel", "title", "browse", "plain"];
    const types = ["movie", "series", "live", "any"];
    plan = {
      kind: kinds.includes(o.kind) ? o.kind : "plain",
      terms: list(o.terms, 6, 40),
      titles: list(o.titles, 12, 70),
      type: types.includes(o.type) ? o.type : "any",
      say: str(o.say, 90),
    };
  } catch (e) {
    return json({ ok: false, error: "ia no disponible" }, 503);
  }
  await cachePut(env, key, plan);
  return json({ ok: true, via: lastVia, ...plan });
}

// ── Guía de programación ──

const EPG_PROMPT = `Empareja canales de TV con su guía de programación.
Para cada canal ("n") hay una lista de guías candidatas ("c", con índice desde 0). Elige la guía que es
EL MISMO canal (misma señal y mismo país o versión, si se nota). Si ninguna es claramente el mismo canal, usa -1.
Cuidado con números ("ESPN 2" no es "ESPN 3") y variantes ("+", "Plus", "Premium").
Responde SOLO con JSON: {"r":[índice por cada canal, en el mismo orden]}.`;

export async function aiEpg(req, env) {
  let body;
  try { body = await req.json(); } catch { return json({ error: "json inválido" }, 400); }
  const items = (Array.isArray(body.items) ? body.items : []).slice(0, 25).map((it) => ({
    n: str(it?.n, 80),
    c: list(it?.c, 12, 80),
  })).filter((it) => it.n && it.c.length);
  if (!items.length) return json({ ok: true, r: [] });
  // Lo ya resuelto (por nombre de canal + candidatos) no se vuelve a preguntar
  const keys = items.map((it) => "e|" + norm(it.n) + "|" + it.c.map(norm).join("~"));
  const out = new Array(items.length).fill(null);
  const ask1 = [];
  for (let i = 0; i < items.length; i++) {
    const hit = await cacheGet(env, keys[i], EPG_TTL);
    if (hit && typeof hit.g === "string") {
      out[i] = hit.g ? items[i].c.indexOf(hit.g) : -1;
    } else ask1.push(i);
  }
  if (ask1.length) {
    let r;
    try {
      const payload = ask1.map((i) => ({ n: items[i].n, c: items[i].c }));
      const o = await ask(env, EPG_PROMPT, JSON.stringify(payload), 40 + ask1.length * 6);
      r = Array.isArray(o.r) ? o.r : [];
    } catch (e) {
      return json({ ok: false, error: "ia no disponible", r: out }, 503);
    }
    for (let j = 0; j < ask1.length; j++) {
      const i = ask1[j];
      const v = Number.isInteger(r[j]) && r[j] >= 0 && r[j] < items[i].c.length ? r[j] : -1;
      out[i] = v;
      await cachePut(env, keys[i], { g: v >= 0 ? items[i].c[v] : "" });
    }
  }
  return json({ ok: true, via: ask1.length ? lastVia : "cache", r: out });
}

// ── Vigilante de señal: ¿la imagen es un error? ──

const FRAME_PROMPT = `Eres el vigilante de una app de TV en vivo (IPTV). Te muestran un cuadro de un canal
que lleva varios segundos con la imagen quieta. Decide si el canal está FALLANDO o si es contenido normal.
Falla ("bad": true): letrero de "canal no disponible", "señal no disponible", "no signal", "stream offline",
"este canal no está disponible en tu región", error de servidor o de cuenta, "contacte a su proveedor",
barras de colores de prueba, pantalla negra o casi negra, pantalla gris o de un solo color, logo solo
de "sin señal", imagen rota o pixelada por completo.
Normal ("bad": false): cualquier programa, noticia, partido, película, publicidad, gráfico de un noticiero,
emisora de radio con imagen fija o carátula, logo del canal sobre un programa, cuenta regresiva de un evento.
Si dudas, "bad": false.
Responde SOLO con JSON: {"bad": true|false, "kind": "error"|"bars"|"black"|"blank"|"normal", "why": "frase corta en español"}`;

export async function aiFrame(req, env) {
  let body;
  try { body = await req.json(); } catch { return json({ error: "json inválido" }, 400); }
  const img = String(body.img || "");
  if (img.length < 200 || img.length > 400_000 || !/^[A-Za-z0-9+/=]+$/.test(img)) return json({ error: "imagen inválida" }, 400);
  const name = str(body.n, 80);
  try {
    const o = await ask(env, FRAME_PROMPT, [
      { type: "text", text: `Canal: ${name || "desconocido"}` },
      { type: "image_url", image_url: { url: "data:image/jpeg;base64," + img } },
    ], 120);
    const kinds = ["error", "bars", "black", "blank", "normal"];
    return json({ ok: true, via: lastVia, bad: o.bad === true, kind: kinds.includes(o.kind) ? o.kind : "normal", why: str(o.why, 120) });
  } catch (e) {
    return json({ ok: false, error: "ia no disponible" }, 503);
  }
}

// ── Lo mejor de hoy: lo más atractivo de la guía ──

const TODAY_PROMPT = `Eres el programador de una app de TV para familias de Latinoamérica (sobre todo Colombia).
Te doy programas de la guía de hoy, uno por línea: "índice|hora|canal|título|categoría|marcas".
Elige hasta 12 que valga la pena destacar para ver hoy: partidos importantes (liga colombiana, Selección,
Copa Libertadores/Sudamericana, Champions, grandes ligas europeas, NBA/NFL/MLB en definiciones), boxeo/UFC/F1,
finales, estrenos de películas, conciertos, eventos especiales. Prefiere lo EN VIVO y lo que empieza pronto.
Evita repetidos (el mismo partido en varios canales: elige uno), noticieros normales, televentas,
programas de relleno y repeticiones. Para cada uno, una razón corta y llamativa en español.
Si te dan los GUSTOS del perfil (canales que más ve), dale prioridad a lo que encaja con ellos
(sin dejar fuera lo realmente imperdible del día) y menciónalo en la razón cuando aplique.
Si es un perfil de NIÑOS, elige solo contenido apto para niños (animación, familia, deportes sin violencia).
Responde SOLO con JSON: {"picks":[{"i":índice,"why":"frase corta"}]}`;

export async function aiToday(req, env) {
  let body;
  try { body = await req.json(); } catch { return json({ error: "json inválido" }, 400); }
  const k = str(body.k, 120);
  const items = (Array.isArray(body.items) ? body.items : []).slice(0, 600).map((x) => str(x, 160));
  if (!k || !items.length) return json({ error: "faltan datos" }, 400);
  // Se comparte por día, franja de 3 horas y países de la guía: un solo pedido a la IA para todos
  const key = "t|" + k;
  const hit = await cacheGet(env, key, 3 * 3600 * 1000);
  if (hit) return json({ ok: true, cached: true, ...hit });
  try {
    const now = str(body.now, 60);
    const taste = str(body.taste, 400);
    const head = (now ? `Ahora es ${now}.\n` : "") + (taste ? `Gustos del perfil: ${taste}\n` : "") +
      (body.kids === true ? "Es un perfil de NIÑOS.\n" : "");
    const o = await ask(env, TODAY_PROMPT, head + items.map((s, i) => i + "|" + s).join("\n"), 900);
    const picks = (Array.isArray(o.picks) ? o.picks : [])
      .filter((p) => Number.isInteger(p?.i) && p.i >= 0 && p.i < items.length)
      .slice(0, 12).map((p) => ({ i: p.i, why: str(p.why, 90), t: items[p.i] }));
    const out = { picks };
    await cachePut(env, key, out);
    await cachePut(env, "t|diag", { ts: Date.now(), items: items.length, picks: picks.length, via: lastVia }).catch(() => {});
    return json({ ok: true, via: lastVia, ...out });
  } catch (e) {
    await cachePut(env, "t|diag", { ts: Date.now(), items: items.length, error: String(e).slice(0, 200) }).catch(() => {});
    return json({ ok: false, error: "ia no disponible" }, 503);
  }
}

// ── ¿Qué estoy viendo? ──

const WHAT_PROMPT = `Eres el asistente de una app de TV en vivo. La persona pregunta "¿qué estoy viendo?".
Te doy el canal, lo que dice la guía en este momento y una foto de la pantalla.
Responde en español, claro y breve, usando la foto, el texto que se vea en pantalla (marcadores, títulos,
créditos, nombres en grafismos) y la guía. Si es una película o serie: cuál es, de qué trata en una frase
y algún dato útil (año, protagonistas si aparecen en la guía o en pantalla). Si es deporte: quiénes juegan,
el marcador y el minuto si se ven, y la competencia. Si es noticia: el tema. No identifiques a personas
por su cara: solo nombra a alguien si su nombre aparece en pantalla o en la guía. Si no se puede saber, dilo.
SERIES: intenta decir el capítulo exacto: serie, temporada, número de capítulo y nombre del capítulo.
Úsalo en este orden: (1) lo que diga la guía (temporada/episodio, subtítulo del episodio, descripción),
(2) el texto en pantalla, (3) lo que sepas de la serie reconociendo la escena y la trama de la descripción.
Si viene de la guía o de la pantalla, "sure": true. Si lo deduces por la escena o la trama, "sure": false.
Si no lo puedes saber, deja season/episode en 0 y episodeTitle vacío. El nombre del capítulo, como se conoce
en Latinoamérica y entre paréntesis el original si es distinto.
Responde SOLO con JSON: {"title":"título corto","text":"2 a 4 frases","facts":["dato corto", "..."],
"series":"nombre de la serie o vacío","season":0,"episode":0,"episodeTitle":"","sure":false}`;

export async function aiWhat(req, env) {
  let body;
  try { body = await req.json(); } catch { return json({ error: "json inválido" }, 400); }
  const img = String(body.img || "");
  if (img.length < 200 || img.length > 700_000 || !/^[A-Za-z0-9+/=]+$/.test(img)) return json({ error: "imagen inválida" }, 400);
  const ctx = [`Canal: ${str(body.n, 80) || "desconocido"}`];
  if (body.prog) ctx.push(`Guía ahora: ${str(body.prog, 120)}`);
  if (body.desc) ctx.push(`Descripción en la guía: ${str(body.desc, 400)}`);
  if (body.ep) ctx.push(`Episodio según la guía: ${str(body.ep, 60)}`);
  try {
    const o = await ask(env, WHAT_PROMPT, [
      { type: "text", text: ctx.join("\n") },
      { type: "image_url", image_url: { url: "data:image/jpeg;base64," + img } },
    ], 500);
    const num = (v) => Math.max(0, Math.min(999, Math.floor(Number(v) || 0)));
    const via = lastVia;
    const series = str(o.series, 80), season = num(o.season), episode = num(o.episode);
    let epTitle = str(o.episodeTitle, 120);
    let sure = o.sure === true;
    // El nombre del capítulo solo es "seguro" si venía en la guía; si no, la app lo confirma con TMDB
    const guide = norm(`${body.prog || ""} ${body.desc || ""}`);
    if (epTitle && !guide.includes(norm(epTitle.split("(")[0]))) sure = false;
    return json({
      ok: true, via, title: str(o.title, 100), text: str(o.text, 700), facts: list(o.facts, 5, 100),
      series, season, episode, episodeTitle: epTitle, sure,
    });
  } catch (e) {
    return json({ ok: false, error: "ia no disponible" }, 503);
  }
}

// ── ¿Son el mismo canal? (para el respaldo con nombres muy distintos) ──

const SAME_PROMPT = `Te doy el nombre de un canal de TV ("n") y una lista de nombres de otros servidores ("c", índice desde 0).
Di cuáles son EXACTAMENTE el mismo canal (misma señal; distinta calidad HD/FHD/SD o prefijos de país sí cuentan
como el mismo). NO son el mismo: otra versión regional distinta (CNN International ≠ CNN en Español),
otro número (ESPN 2 ≠ ESPN 3), "+" o "Plus" distinto (Win Sports ≠ Win Sports+). En la duda, no.
Responde SOLO con JSON: {"same":[índices]}`;

export async function aiSame(req, env) {
  let body;
  try { body = await req.json(); } catch { return json({ error: "json inválido" }, 400); }
  const name = str(body.n, 80);
  const c = list(body.c, 20, 80);
  if (!name || !c.length) return json({ ok: true, same: [] });
  const key = "m|" + norm(name) + "|" + c.map(norm).join("~");
  const hit = await cacheGet(env, key, 30 * 24 * 3600 * 1000);
  if (hit) return json({ ok: true, cached: true, same: hit.same });
  try {
    const o = await ask(env, SAME_PROMPT, JSON.stringify({ n: name, c }), 120);
    const same = (Array.isArray(o.same) ? o.same : []).filter((i) => Number.isInteger(i) && i >= 0 && i < c.length);
    await cachePut(env, key, { same });
    return json({ ok: true, via: lastVia, same });
  } catch (e) {
    return json({ ok: false, error: "ia no disponible" }, 503);
  }
}

// ── ¿Qué estoy viendo? con audio: capítulo de series sin guía (canales 24/7) ──
// Paso 1 (/v1/ai/what2): fotos + 20 s de audio → qué es, lo que se dice y hasta 5 capítulos candidatos.
// Paso 2 (/v1/ai/pick): la app trae de TMDB el resumen real de esos candidatos y la IA elige cuál
// coincide con lo que se dijo (o ninguno). Lo identificado se comparte unos minutos por canal.

const WHAT2_PROMPT = WHAT_PROMPT.replace(/SERIES:[\s\S]*$/, "") + `
Además te doy unos segundos del AUDIO del canal (diálogos) y varias fotos seguidas. Los diálogos son la
mejor pista para saber el capítulo exacto de una serie: úsalos.
- "transcript": lo esencial de lo que se dice (en el idioma original, máx. 300 caracteres).
- "candidates": si es una serie, hasta 5 capítulos posibles {"season":n,"episode":n}, el más probable primero,
  según los diálogos, las escenas y personajes que aparecen. Si la guía trae temporada y episodio, ese primero.
Responde SOLO con JSON: {"title":"título corto","text":"2 a 4 frases","facts":["dato corto"],
"series":"nombre de la serie (como se conoce en Latinoamérica) o vacío","transcript":"",
"candidates":[{"season":0,"episode":0}],"fromGuide":false}`;

const PICK_PROMPT = `Debes decir qué capítulo de una serie se está viendo.
Te doy lo que se dijo en pantalla (transcript), la escena descrita y varios capítulos candidatos con su
resumen REAL. Elige el capítulo cuyo resumen coincide con los diálogos y la escena. Si ninguno coincide
claramente, "i": -1. No elijas por adivinar.
Responde SOLO con JSON: {"i": índice o -1, "confidence": "alta"|"media"|"baja", "why": "frase corta"}`;

const b64ok = (s, max) => typeof s === "string" && s.length > 200 && s.length < max && /^[A-Za-z0-9+/=]+$/.test(s);
const watchKey = (n, prog) => "w|" + norm(n) + "|" + norm(prog);

export async function aiWhat2(req, env) {
  let body;
  try { body = await req.json(); } catch { return json({ error: "json inválido" }, 400); }
  const imgs = (Array.isArray(body.imgs) ? body.imgs : []).filter((i) => b64ok(i, 400_000)).slice(0, 3);
  const audio = b64ok(body.audio, 1_400_000) ? body.audio : "";
  if (!imgs.length) return json({ error: "imagen inválida" }, 400);
  // Alguien ya lo identificó en este canal hace poco: se responde al instante
  const shared = await cacheGet(env, watchKey(body.n, body.prog), 6 * 60 * 1000);
  if (shared) return json({ ok: true, cached: true, ...shared });
  const ctx = [`Canal: ${str(body.n, 80) || "desconocido"}`];
  if (body.prog) ctx.push(`Guía ahora: ${str(body.prog, 120)}`);
  if (body.desc) ctx.push(`Descripción en la guía: ${str(body.desc, 400)}`);
  if (body.ep) ctx.push(`Episodio según la guía: ${str(body.ep, 60)}`);
  if (!audio) ctx.push("(No hay audio disponible: solo las fotos.)");
  const content = [{ type: "text", text: ctx.join("\n") }];
  imgs.forEach((i) => content.push({ type: "image_url", image_url: { url: "data:image/jpeg;base64," + i } }));
  if (audio) content.push({ type: "input_audio", input_audio: { data: audio, format: "wav" } });
  try {
    const o = await ask(env, WHAT2_PROMPT, content, 700);
    const num = (v) => Math.max(0, Math.min(999, Math.floor(Number(v) || 0)));
    const cands = (Array.isArray(o.candidates) ? o.candidates : [])
      .map((c) => ({ season: num(c?.season), episode: num(c?.episode) }))
      .filter((c) => c.season > 0 && c.episode > 0).slice(0, 5);
    return json({
      ok: true, via: lastVia, title: str(o.title, 100), text: str(o.text, 700), facts: list(o.facts, 5, 100),
      series: str(o.series, 80), transcript: str(o.transcript, 300), candidates: cands, fromGuide: o.fromGuide === true,
      heard: !!audio,
    });
  } catch (e) {
    return json({ ok: false, error: "ia no disponible" }, 503);
  }
}

export async function aiPick(req, env) {
  let body;
  try { body = await req.json(); } catch { return json({ error: "json inválido" }, 400); }
  const cands = (Array.isArray(body.cands) ? body.cands : []).slice(0, 5).map((c) => ({
    s: Math.floor(Number(c?.s) || 0), e: Math.floor(Number(c?.e) || 0), name: str(c?.name, 120), overview: str(c?.overview, 600),
  })).filter((c) => c.s > 0 && c.e > 0);
  if (!cands.length) return json({ ok: true, i: -1 });
  const payload = {
    serie: str(body.series, 80), transcript: str(body.transcript, 400), escena: str(body.scene, 500),
    candidatos: cands.map((c, i) => ({ i, temporada: c.s, capitulo: c.e, nombre: c.name, resumen: c.overview })),
  };
  try {
    const o = await ask(env, PICK_PROMPT, JSON.stringify(payload), 150);
    const i = Number.isInteger(o.i) && o.i >= 0 && o.i < cands.length ? o.i : -1;
    const confidence = ["alta", "media", "baja"].includes(o.confidence) ? o.confidence : "baja";
    // Identificado con seguridad: se comparte unos minutos para quien pregunte en el mismo canal
    if (i >= 0 && confidence !== "baja" && body.n && body.result && typeof body.result === "object") {
      const r = body.result;
      await cachePut(env, watchKey(body.n, body.prog), {
        title: str(r.title, 100), text: str(r.text, 700), facts: list(r.facts, 5, 100), series: str(body.series, 80),
        transcript: "", candidates: [{ season: cands[i].s, episode: cands[i].e }], fromGuide: false, heard: true,
        picked: { season: cands[i].s, episode: cands[i].e, name: cands[i].name, confidence },
      });
    }
    return json({ ok: true, via: lastVia, i, confidence, why: str(o.why, 140) });
  } catch (e) {
    return json({ ok: false, error: "ia no disponible" }, 503);
  }
}

// ── Saltar intro y créditos: la IA mira capturas numeradas del capítulo ──
// POST /v1/ai/skip { kind: "intro"|"credits", n: serie, imgs: [hoja jpeg base64 ≤ 2], count, step }
// La app arma "hojas de contacto": fotos chicas numeradas (1, 2, 3…) tomadas cada pocos segundos.

const SKIP_INTRO_PROMPT = `Te doy hojas de contacto con fotos NUMERADAS (el número está arriba a la izquierda
de cada foto) de los primeros minutos de un capítulo de una serie, en orden, una foto cada pocos segundos.
Encuentra la INTRO (secuencia de apertura): el tramo con el título o logo de la serie, la canción del tema,
un montaje de imágenes con los nombres del reparto o del creador sobre las imágenes.
NO es la intro: la escena que va antes (cold open), un "Anteriormente en…", logos de estudio o de la cadena
de pocos segundos, ni una escena normal con un letrero. Si la serie no tiene intro o no la ves clara, -1.
La intro EMPIEZA con la primera imagen de la secuencia de apertura (cuando arranca su montaje y su
canción), aunque el título de la serie aparezca más adelante: no la recortes. TERMINA en la última imagen
del montaje, antes de que vuelva el capítulo (o una cortinilla con el título del episodio). En animación
las escenas del capítulo se parecen a la intro: fíjate en el cambio de ritmo (fin de los cortes rápidos y de
los textos del reparto). Si dudas del final, elige la foto ANTERIOR (es peor saltar parte del capítulo).
"from" = número de la PRIMERA foto de la intro y "to" = número de la ÚLTIMA foto de la intro.
Responde SOLO con JSON: {"from": n o -1, "to": n o -1, "sure": true|false, "why": "frase corta"}`;

const SKIP_CREDITS_PROMPT = `Te doy una hoja de contacto con fotos NUMERADAS (el número está arriba a la izquierda
de cada foto) del final de un capítulo de una serie, en orden, una foto cada pocos segundos.
¿En cuál foto empiezan los CRÉDITOS FINALES? Créditos = listas de nombres de reparto y equipo: texto sobre
fondo negro o de color, texto que sube, la imagen achicada a un lado con los nombres al otro lado.
NO son créditos: subtítulos, un letrero o fecha en una escena, un "Continuará" corto, una escena oscura.
Si en ninguna foto hay créditos, -1.
Responde SOLO con JSON: {"at": número de la primera foto con créditos o -1, "sure": true|false, "why": "frase corta"}`;

export async function aiSkip(req, env) {
  let body;
  try { body = await req.json(); } catch { return json({ error: "json inválido" }, 400); }
  const kind = body.kind === "credits" ? "credits" : body.kind === "intro" ? "intro" : "";
  const imgs = (Array.isArray(body.imgs) ? body.imgs : []).filter((i) => b64ok(i, 900_000)).slice(0, 2);
  const count = Math.max(0, Math.min(200, Math.floor(Number(body.count) || 0)));
  if (!kind || !imgs.length || count < 2) return json({ error: "datos inválidos" }, 400);
  const ctx = [`Serie: ${str(body.n, 80) || "desconocida"}`, `Fotos: de la 1 a la ${count}, una cada ${Math.max(1, Math.min(30, Number(body.step) || 4))} s.`];
  const content = [{ type: "text", text: ctx.join("\n") }];
  imgs.forEach((i) => content.push({ type: "image_url", image_url: { url: "data:image/jpeg;base64," + i } }));
  try {
    // La intro es más difícil: primero Flash. Los créditos se ven fácil: primero Flash-Lite (más cupo).
    const o = await ask(env, kind === "intro" ? SKIP_INTRO_PROMPT : SKIP_CREDITS_PROMPT, content, 150, kind === "credits");
    const n = (v) => { const x = Math.floor(Number(v)); return Number.isFinite(x) && x >= 1 && x <= count ? x : -1; };
    const out = { ok: true, via: lastVia, sure: o.sure === true, why: str(o.why, 120) };
    if (kind === "intro") { out.from = n(o.from); out.to = n(o.to); if (out.to < out.from) { out.from = -1; out.to = -1; } }
    else out.at = n(o.at);
    return json(out);
  } catch (e) {
    return json({ ok: false, error: "ia no disponible" }, 503);
  }
}

// ── Guía automática con IA: ¿cuál guía corresponde a lo que se ve en el canal? ──

const GUIDE_PROMPT = `Eres el asistente de una app de TV en vivo. Te doy una FOTO de lo que se ve ahora en un canal,
el nombre del canal ("n"), lo que dice su guía actual ("cur") y una lista de guías candidatas ("g", índice desde 0),
cada una con lo que está dando AHORA ("ahora"). Di cuál guía corresponde a lo que se ve.
Fíjate en el marcador y los escudos, los nombres de equipos o programas, logos y textos en pantalla.
Si la guía actual ya coincide, o ninguna candidata coincide CLARAMENTE, responde -1. En la duda, -1.
Responde SOLO con JSON: {"pick": índice o -1, "sure": true|false, "seen": "qué se ve, en pocas palabras"}`;

export async function aiGuide(req, env) {
  let body;
  try { body = await req.json(); } catch { return json({ error: "json inválido" }, 400); }
  const img = String(body.img || "");
  if (img.length < 200 || img.length > 500_000 || !/^[A-Za-z0-9+/=]+$/.test(img)) return json({ error: "imagen inválida" }, 400);
  const g = (Array.isArray(body.g) ? body.g : []).slice(0, 24).map((x) => ({ guia: str(x && x.name, 80), ahora: str(x && x.now, 120) }));
  if (!g.length) return json({ ok: true, pick: -1 });
  try {
    const o = await ask(env, GUIDE_PROMPT, [
      { type: "text", text: JSON.stringify({ n: str(body.n, 80), cur: str(body.cur, 120), g }) },
      { type: "image_url", image_url: { url: "data:image/jpeg;base64," + img } },
    ], 200);
    const pick = Number.isInteger(o.pick) && o.pick >= 0 && o.pick < g.length ? o.pick : -1;
    return json({ ok: true, via: lastVia, pick, sure: o.sure === true, seen: str(o.seen, 120) });
  } catch (e) {
    return json({ ok: false, error: "ia no disponible" }, 503);
  }
}

// ── ✨ Para ti: películas y series según lo que ha visto cada perfil ──

const FORYOU_PROMPT = `Eres el recomendador de una app de películas y series. Te doy los GUSTOS de una persona
(títulos que está viendo, que terminó o que guardó) y una lista numerada de títulos disponibles en su servidor.
Elige hasta 12 de la lista que esa persona probablemente disfrute: mismo género, tono, actores, directores,
franquicia o época, y mezcla películas y series si encajan. Prefiere títulos conocidos y bien valorados.
No repitas el mismo título en distintas versiones. No elijas nada que ya esté en sus gustos.
Para cada uno, una razón muy corta en español (máximo 8 palabras), por ejemplo "Si te gustó Breaking Bad"
o "Del mismo director de Interestelar".
Si es un perfil de NIÑOS, elige solo títulos aptos para niños.
Responde SOLO con JSON: {"picks":[{"i":índice,"why":"razón corta"}]}`;

export async function aiForYou(req, env) {
  let body;
  try { body = await req.json(); } catch { return json({ error: "json inválido" }, 400); }
  const k = str(body.k, 120);
  const taste = str(body.taste, 600);
  const items = (Array.isArray(body.items) ? body.items : []).slice(0, 450).map((x) => str(x, 110));
  if (!k || !taste || items.length < 8) return json({ error: "faltan datos" }, 400);
  // Mismo perfil, mismos gustos y mismo catálogo: se responde lo guardado (12 horas)
  const key = "f|" + k;
  const hit = await cacheGet(env, key, 12 * 3600 * 1000);
  if (hit) return json({ ok: true, cached: true, ...hit });
  try {
    const head = `Gustos: ${taste}\n` + (body.kids === true ? "Es un perfil de NIÑOS.\n" : "");
    const o = await ask(env, FORYOU_PROMPT, head + items.map((s, i) => i + "|" + s).join("\n"), 700);
    const picks = (Array.isArray(o.picks) ? o.picks : [])
      .filter((p) => Number.isInteger(p?.i) && p.i >= 0 && p.i < items.length)
      .slice(0, 12).map((p) => ({ i: p.i, why: str(p.why, 80) }));
    const out = { picks };
    if (picks.length) await cachePut(env, key, out);
    return json({ ok: true, via: lastVia, ...out });
  } catch (e) {
    return json({ ok: false, error: "ia no disponible" }, 503);
  }
}
