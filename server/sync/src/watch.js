// Libreta del vigilante: un celular en casa prueba los canales en vivo de tus listas y sube
// cómo le fue a cada uno (funciona, lento o caído). Las apps la descargan y van directo a la
// copia que funciona. Solo viaja la huella del servidor y el número del canal: nunca usuario
// ni contraseña.
//
// POST /v1/watch      { items:[{ s, id, st, ms, kb, t }] }   st: 0 bien · 1 lento · 2 caído
//                      (máx. 300 por envío; el vigilante solo manda lo que cambió)
// POST /v1/watch/get  { s:[srv…], since }                    → { now, r:{ srv:{ id:[st, ms, kb, edadSeg] } } }

const json = (obj, status = 200) =>
  new Response(JSON.stringify(obj), { status, headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" } });

const SRV = /^[a-f0-9]{16,64}$/;
const ID = /^[A-Za-z0-9_.-]{1,40}$/;
const n = (v, max) => Math.max(0, Math.min(max, Math.floor(Number(v) || 0)));
const DAY = 24 * 3600 * 1000;

export async function watchPost(req, env) {
  let body;
  try { body = await req.json(); } catch { return json({ error: "json inválido" }, 400); }
  const now = Date.now();
  const items = (Array.isArray(body.items) ? body.items : []).slice(0, 300)
    .filter((x) => SRV.test(String(x?.s)) && ID.test(String(x?.id)));
  const stmts = items.map((x) => {
    const t = Math.min(now, Math.max(now - DAY, Number(x.t) || now));
    return env.DB.prepare(
      `INSERT INTO watch (srv, id, st, ms, kb, ts) VALUES (?1, ?2, ?3, ?4, ?5, ?6)
       ON CONFLICT (srv, id) DO UPDATE SET st = ?3, ms = ?4, kb = ?5, ts = ?6 WHERE ?6 >= watch.ts`
    ).bind(String(x.s), String(x.id), n(x.st, 2), n(x.ms, 60000), n(x.kb, 200000), t);
  });
  if (stmts.length) await env.DB.batch(stmts);
  // De vez en cuando se borra lo muy viejo (más de 7 días sin revisar)
  if (Math.random() < 0.02) await env.DB.prepare("DELETE FROM watch WHERE ts < ?1").bind(now - 7 * DAY).run();
  return json({ ok: true, n: stmts.length });
}

export async function watchGet(req, env) {
  let body;
  try { body = await req.json(); } catch { return json({ error: "json inválido" }, 400); }
  const now = Date.now();
  // Solo lo que cambió desde la última consulta (máx. 3 días atrás)
  const since = Math.max(now - 3 * DAY, Number(body.since) || 0);
  const out = {};
  for (const s of (Array.isArray(body.s) ? body.s : []).map(String).filter((x) => SRV.test(x)).slice(0, 12)) {
    const rows = await env.DB.prepare("SELECT id, st, ms, kb, ts FROM watch WHERE srv = ?1 AND ts > ?2 LIMIT 20000")
      .bind(s, since).all();
    const m = {};
    for (const r of rows.results || []) m[r.id] = [r.st, r.ms, r.kb, Math.round((now - r.ts) / 1000)];
    out[s] = m;
  }
  return json({ ok: true, now, r: out });
}
