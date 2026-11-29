#!/usr/bin/env python3
"""
Logos de canales para la app: baja la base pública de iptv-org (canales y logos) y arma un
SQL para la tabla `logos` del servidor (clave del nombre → enlace del logo).

La clave del nombre se calcula IGUAL que en la app (ChannelLogos.key en Kotlin):
minúsculas y sin tildes, sin lo que va entre paréntesis o corchetes, solo lo que va después
del último ":" o "|" (prefijos como "ARGENTINA:" o "CO |"), sin palabras de calidad
(HD, FHD, 4K…) ni "tv", y todo junto ("TyC Sports 2" → "tycsports2").
"""
import json, re, sys, unicodedata, urllib.request

API = "https://iptv-org.github.io/api"
# Si dos canales de países distintos dan la misma clave, gana el del país que va antes
PRIORITY = ["CO", "AR", "MX", "US", "ES", "CL", "PE", "VE", "EC", "UY", "PY", "BO", "CR", "PA", "DO", "PR",
            "GT", "HN", "SV", "NI", "CU", "BR", "CA", "GB", "PT", "FR", "IT", "DE"]
DROP = {"hd", "fhd", "uhd", "sd", "4k", "8k", "hevc", "h264", "h265", "hq", "lq", "fullhd", "1080p", "720p", "1080",
        "720", "480p", "60fps", "50fps", "fps", "backup", "alt", "lat", "latino", "tv"}


def key(name: str) -> str:
    s = unicodedata.normalize("NFD", (name or "").lower())
    s = "".join(c for c in s if unicodedata.category(c) != "Mn")
    s = re.sub(r"\[[^\]]*\]|\([^)]*\)", " ", s)
    parts = [p for p in re.split(r"[:|]", s) if re.search(r"[a-z0-9]", p)]
    if parts:
        s = parts[-1]
    s = s.replace("&", " and ").replace("+", " plus ")
    toks = re.findall(r"[a-z0-9]+", s)
    kept = [t for t in toks if t not in DROP]
    return "".join(kept or toks)[:60]


def get(path):
    with urllib.request.urlopen(f"{API}/{path}", timeout=120) as r:
        return json.load(r)


def main(out, existing=None, allow_full=False):
    channels = get("channels.json")
    logos = get("logos.json")
    best = {}
    for l in logos:
        fmt = (l.get("format") or "").upper()
        url = l.get("url") or ""
        if not url.startswith("https://") or fmt == "SVG" or url.lower().endswith(".svg"):
            continue
        score = (l.get("feed") is None, (l.get("width") or 0) >= (l.get("height") or 0), min(l.get("width") or 0, 1000))
        cur = best.get(l["channel"])
        if cur is None or score > cur[0]:
            best[l["channel"]] = (score, url)
    rank = {c: i for i, c in enumerate(PRIORITY)}
    channels.sort(key=lambda c: rank.get(c.get("country") or "", 999))
    table = {}
    for c in channels:
        if c.get("closed") or c.get("is_nsfw"):
            continue
        url = best.get(c["id"], (None, c.get("logo") or ""))[1]
        if not url:
            continue
        for n in [c.get("name", "")] + list(c.get("alt_names") or []):
            k = key(n)
            if len(k) >= 2 and k not in table:
                table[k] = url
    # Solo se escribe lo que cambió respecto a lo que ya está en el servidor (el plan gratis de
    # Cloudflare permite 100.000 filas escritas al día; cargar todo de nuevo gasta ~60.000)
    old = {}
    if existing:
        try:
            data = json.load(open(existing))
            for block in (data if isinstance(data, list) else [data]):
                for r in block.get("results", []):
                    old[r["k"]] = r["url"]
        except Exception as e:
            print("No se pudo leer lo que ya hay:", e)
            if not allow_full:
                raise SystemExit("Sin la lista actual no se carga todo de nuevo (gastaría el cupo del día). Usa --completo si es a propósito.")
    changed = [(k, u) for k, u in table.items() if old.get(k) != u]
    gone = [k for k in old if k not in table]
    with open(out, "w") as f:
        for i in range(0, len(gone), 400):
            f.write("DELETE FROM logos WHERE k IN (%s);\n" % ",".join("'%s'" % k.replace("'", "''") for k in gone[i:i + 400]))
        for i in range(0, len(changed), 400):
            vals = ",".join("('%s','%s')" % (k.replace("'", "''"), u.replace("'", "''")) for k, u in changed[i:i + 400])
            f.write(f"INSERT OR REPLACE INTO logos (k, url) VALUES {vals};\n")
        if not changed and not gone:
            f.write("SELECT 1;\n")
    print(f"{len(table)} claves, {len(best)} logos · en el servidor {len(old)} · a escribir {len(changed)} nuevas o cambiadas, {len(gone)} a borrar")
    if len(changed) + len(gone) > 40000 and not allow_full:
        raise SystemExit("Demasiados cambios de una vez (gastaría el cupo del día). Revisa o usa --completo.")
    # Pruebas rápidas de la clave
    for a, b in [("ARGENTINA: TYC SPORTS #2 • HD", "tycsports2"), ("CO | Caracol TV FHD", "caracol"), ("ESPN Premium HD", "espnpremium")]:
        assert key(a) == b, (a, key(a))
    for k in ["tycsports", "espn", "caracol", "winsports"]:
        print(k, "→", table.get(k, "(no)"))


if __name__ == "__main__":
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    main(args[0] if args else "logos.sql", args[1] if len(args) > 1 else None, "--completo" in sys.argv)
