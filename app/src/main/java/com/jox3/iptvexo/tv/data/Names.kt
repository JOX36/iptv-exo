package com.jox3.iptvexo.tv.data

// Expresiones compiladas una sola vez (antes se compilaban en cada llamada: gastaban memoria en el TV box)
private val RX_NAMES_1 = Regex("\\s{2,}")
private val RX_NAMES_2 = Regex("\\s*\\(\\d{4}\\)\\s*$")
private val RX_NAMES_3 = Regex("(?i)^(episodio|episode|cap[ií]tulo|ep\\.?)\\s*\\d+$")
private val RX_NAMES_4 = Regex("\\p{M}+")
private val RX_NAMES_5 = Regex("[^A-Z0-9]+")
private val RX_NAMES_6 = Regex("\\s+")

/**
 * Nombres limpios para mostrar: quita los prefijos de código que ponen los servidores
 * ("TV | Noticias" → "Noticias", "N | Telemundo Noticias" → "Telemundo Noticias",
 * "Rel | EWTN" → "EWTN", "CO: Deportes" → "Deportes").
 *
 * También quita lo que los servidores le agregan de adorno: emojis, estrellas y símbolos
 * ("★-COLOMBIA-★" → "COLOMBIA", "*CARACOL*" → "CARACOL"), el país pegado al canal
 * ("COL CARACOL" → "CARACOL") y códigos internos al final ("A&E HD 70-61" → "A&E HD").
 * Las categorías reciben después el emoji de la app ("🇨🇴 COLOMBIA"), siempre el mismo estilo.
 *
 * Si el prefijo era de calidad o idioma (4K, FHD, LAT, SUB…) no se pierde: pasa al final
 * entre paréntesis ("4K | Dune" → "Dune (4K)"), porque esa información sí sirve.
 */
object Names {
    /** Separadores "tipo barra" entre el código y el nombre. */
    private val BAR = Regex("^\\s*([^|│┃¦•●]{1,8}?)\\s*[|│┃¦•●]\\s*(.+)$")
    /** "CO: Deportes", "LAT - Acción", "ES » Cine": código corto en MAYÚSCULAS + separador. */
    private val CODE = Regex("^\\s*([A-Z0-9+]{1,4})\\s*(?::|»|›|\\s-\\s)\\s*(.+)$")
    /** Prefijos genéricos que no son parte del nombre (tipo, país, sección). */
    private val GENERIC = setOf(
        "TV", "PREMIUM", "NOTI", "CUL", "ENT", "KIDS", "REL", "NOT", "NEWS", "DEP", "INF", "DOC", "MUS", "VIP", "PPV", "VOD", "SER", "PEL",
        "USA", "LAT", "ARG", "COL", "MEX", "ESP", "PER", "CHI", "VEN", "ECU", "URU", "PAR", "BOL", "BRA", "CAN", "EUR",
    )
    private val KEEP = setOf(
        "4K", "UHD", "FHD", "HD", "SD", "HEVC", "H265", "8K",
        "LAT", "LATINO", "CAST", "ESP", "SUB", "SUBT", "VOSE", "DUAL", "ENG", "EN",
    )

    /**
     * @param titles true para películas y series: solo se quitan prefijos con barra
     *   (un título como "DC: La Liga…" no se toca).
     */
    fun clean(raw: String, titles: Boolean = false): String {
        var s = strip(raw)
        val kept = ArrayList<String>(2)
        repeat(3) {
            val m = BAR.find(s) ?: (if (titles) null else CODE.find(s)) ?: return@repeat
            val code = m.groupValues[1].trim()
            val rest = m.groupValues[2].trim()
            // Solo códigos cortos de una palabra ("TV", "N", "Rel", "CO", "24/7" no: tiene números y barra)
            if (code.isEmpty() || code.contains(' ') || rest.length < 2) return@repeat
            // Solo prefijos de 1–2 letras (N, TV, CO, MX…) o códigos genéricos conocidos;
            // "ESPN | 1 ARG" se queda tal cual (ESPN es parte del nombre).
            val up = code.uppercase()
            if (code.length > 2 && up !in GENERIC && up !in KEEP) return@repeat
            if (code.uppercase() in KEEP) kept += code.uppercase()
            s = rest
        }
        s = s.replace(RX_NAMES_1, " ").trim()
        if (s.isEmpty()) return raw.trim()
        return if (kept.isEmpty() || kept.all { s.contains(it, ignoreCase = true) }) s
        else "$s (${kept.distinct().joinToString(" · ")})"
    }

    private val ES = java.util.Locale("es")

    /** Nombre de canal para mostrar: limpio y en MAYÚSCULAS (se lee mejor a distancia). */
    private val EP_CODE = Regex("(?i)^.*?(?:\\bS\\s?\\d{1,2}\\s?[ .x-]?\\s?E\\s?\\d{1,3}\\b|\\b\\d{1,2}x\\d{1,3}\\b|\\bT\\d{1,2}\\s?E\\d{1,3}\\b)\\s*[-–—|:·.]*\\s*")
    private val EP_EDGES = Regex("^[\\s\\-–—|:·.]+|[\\s\\-–—|:·.]+$")

    /**
     * Nombre limpio de un capítulo: los servidores suelen mandar "Los Simpson - S04E01 - Kampamento Krusty".
     * Se quita la serie y el código de temporada/capítulo → "Kampamento Krusty". Si no queda nada, "".
     */
    fun episodeTitle(raw: String, series: String = ""): String {
        var t = raw.trim()
        if (t.isEmpty()) return ""
        EP_CODE.find(t)?.let { m -> if (m.range.first == 0) t = t.substring(m.range.last + 1) }
        val sr = series.replace(RX_NAMES_2, "").trim()
        if (sr.length >= 3 && t.startsWith(sr, ignoreCase = true)) t = t.substring(sr.length)
        t = t.replace(EP_EDGES, "").trim()
        if (sr.isNotEmpty() && t.equals(sr, ignoreCase = true)) return ""
        if (RX_NAMES_3.matches(t)) return ""
        return t
    }

    fun channel(raw: String): String {
        var s = clean(raw)
        // País completo delante con ":" o "|": "COLOMBIA: CARACOL #2", "ARGENTINA | TYC SPORTS", "USA: ESPN"
        COUNTRY_PREFIX.find(s)?.let { m ->
            val c = plain(m.groupValues[1]).uppercase(ES).trim()
            if (m.groupValues[2].trim().length >= 2 && (COUNTRIES.any { it.first == c } || c in CODES)) s = m.groupValues[2].trim()
        }
        // País pegado delante sin separador: "COL CARACOL", "MEX Las Estrellas" (códigos de 3 letras)
        LEAD_COUNTRY.find(s)?.let { m -> if (m.groupValues[2].length >= 2) s = m.groupValues[2] }
        // Códigos internos al final: "70-61", y el número pegado a la calidad ("SD 70" → "SD")
        s = s.replace(TAIL_CODE, "").replace(QUALITY_NUM, "$1").trim()
        return (s.ifBlank { clean(raw) }).uppercase(ES)
    }

    /**
     * Limpia los nombres de los canales de UNA categoría. Si la mayoría repite el mismo prefijo
     * con barra ("PREMIUM | SPACE HD", "PREMIUM | CINEMAX HD"), ese prefijo sobra y se quita.
     * No se quita si lo que queda empieza por número ("ESPN | 2" se queda igual).
     */
    fun channelList(raws: List<String>, category: String = ""): List<String> {
        val parts = raws.map { r -> SHARED.find(strip(r))?.let { m -> m.groupValues[1].trim().uppercase(ES) to m.groupValues[2].trim() } }
        val top = parts.filterNotNull().groupingBy { it.first }.eachCount().maxByOrNull { it.value }
        val prefix = top?.takeIf { it.value >= 3 && it.value * 10 >= raws.size * 6 }?.key
        val catWords = words(category)
        return raws.mapIndexed { i, r ->
            val p = parts[i]
            val drop = p != null && p.second.length >= 3 && !p.second[0].isDigit() &&
                (p.first == prefix || fromCategory(p.first, catWords))
            if (drop) channel(p!!.second) else channel(r)
        }
    }

    /** Palabras (sin tildes, en mayúsculas) de un nombre. */
    private fun words(s: String): List<String> =
        java.text.Normalizer.normalize(strip(s).uppercase(ES), java.text.Normalizer.Form.NFD)
            .replace(RX_NAMES_4, "").split(RX_NAMES_5).filter { it.length >= 3 }

    /**
     * El prefijo sale del nombre de la categoría: "NOTI" en "TV NOTICIAS", "PREMIUM" en "CINE PREMIUM",
     * "DEP" en "DEPORTES". Así se quita aunque solo lo tengan algunos canales.
     */
    private fun fromCategory(prefix: String, catWords: List<String>): Boolean {
        val pw = words(prefix)
        if (pw.size != 1 || catWords.isEmpty()) return false
        val w = pw[0]
        return catWords.any { c -> c.startsWith(w) || (c.length >= 4 && w.startsWith(c)) }
    }

    private val NO_EPG = Regex("^(no ?data|no ?info(rmation)?|no ?epg|no ?program(me|a)?( info(rmation)?)?|sin (datos|informaci[oó]n|programaci[oó]n|gu[ií]a)|n/?a|tba|tbd|null|-+|\\.+)$", RegexOption.IGNORE_CASE)

    /** Títulos de guía que en realidad dicen "no hay guía" ("No Data", "Sin información"…). */
    fun isEmptyProgram(title: String) = title.isBlank() || NO_EPG.matches(title.trim())

    /** Quita emojis, banderas, estrellas y símbolos de adorno, y los guiones/asteriscos de las puntas. */
    fun strip(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val cp = raw.codePointAt(i)
            i += Character.charCount(cp)
            val t = Character.getType(cp)
            val junk = t == Character.OTHER_SYMBOL.toInt() ||          // ★ ⭐ ✪ ⚽ 📺 y casi todos los emojis
                t == Character.PRIVATE_USE.toInt() || t == Character.SURROGATE.toInt() ||
                cp in 0x1F1E6..0x1F1FF ||                              // letras de banderas
                cp in 0xFE00..0xFE0F || cp == 0x200D || cp == 0x20E3 || // variantes de emoji, unión, tecla
                cp in 0x1F3FB..0x1F3FF || cp in 0xE0020..0xE007F ||    // tonos de piel, etiquetas
                cp in 0x2190..0x21FF || cp in 0x27F0..0x27FF ||        // flechas: → ← ⇨ ⟶
                cp in 0x2900..0x297F || cp in 0x2B00..0x2BFF ||        // más flechas: ⤷ ⬅ ⮕
                cp in 0x2794..0x27BF                                   // flechas decorativas: ➔ ➜ ➤
            if (junk) sb.append(' ') else sb.appendCodePoint(cp)
        }
        val out = sb.toString()
            .replace(MARK_NUM, " $1")   // "TLC (HD) »2«" → "TLC (HD) 2"
            .replace(EDGE_START, "").replace(EDGE_END, "")
            .replace(RX_NAMES_1, " ").trim()
        return out.ifBlank { raw.trim() }
    }

    /** Adornos en las puntas ("-★-", "**", "~", "•", "|", "=="). No quita "+" de "+18" ni "!" de un título. */
    private val SHARED = Regex("^\\s*([^|│┃¦•●:]{1,20}?)\\s*[|│┃¦•●:]\\s*(.+)$")
    /** "COLOMBIA: CARACOL", "ARGENTINA | TYC": un país completo (o su código) delante. */
    private val COUNTRY_PREFIX = Regex("^\\s*([^:|│┃¦]{2,24}?)\\s*[:|│┃¦]\\s*(.+)$")
    private val EDGE_START = Regex("^[\\s\\-–—_*~=•●·.:|/\\\\#>»«›‹]+")
    private val EDGE_END = Regex("[\\s\\-–—_*~=•●·:|/\\\\#<»«›‹]+$")
    /** Número de copia entre comillas angulares: "»1«", "«2»". */
    private val MARK_NUM = Regex("\\s*[»«›‹]\\s*(\\d{1,2})\\s*[«»‹›]")
    private val LEAD_COUNTRY = Regex("^(COL|MEX|ARG|ESP|PER|CHI|VEN|ECU|URU|PAR|BOL|BRA|CRC|GUA|HON|DOM)\\s+(.+)$", RegexOption.IGNORE_CASE)
    private val TAIL_CODE = Regex("\\s+\\d{1,4}\\s*-\\s*\\d{1,4}$")
    private val QUALITY_NUM = Regex("(?i)\\b(FHD|UHD|HD|SD|4K)\\s+\\d{1,4}$")

    /**
     * Nombre de categoría para mostrar: limpio, en MAYÚSCULAS y con un emoji según el tema
     * o el país ("TV | Deportes" → "⚽ DEPORTES", "CO | Canales" → "🇨🇴 CANALES").
     * Si el servidor ya trae un emoji, se respeta y no se agrega otro.
     */
    fun category(raw: String): String {
        val name = clean(raw).uppercase(ES)
        if (startsWithEmoji(name)) return name
        val e = emojiFor(plain(name)) ?: prefixFlag(raw) ?: return name
        return "$e $name"
    }

    /**
     * Nombre de categoría para la lista de la TV: sin el prefijo de la sección y sin gritar
     * ("SERIES-ACCION" en Series → "Acción", "ULTIMOS TITULOS AGREGADOS" → "Últimos títulos
     * agregados", "MANSION VIP" → "Mansión VIP"). El emoji del comienzo se conserva.
     * Si el servidor ya escribe con minúsculas, se respeta tal cual.
     */
    fun categoryLabel(name: String, section: String = ""): String {
        var t = name.trim()
        var emoji = ""
        if (startsWithEmoji(t)) {
            val sp = t.indexOf(' ')
            if (sp > 0) { emoji = t.substring(0, sp) + " "; t = t.substring(sp + 1).trim() }
        }
        // Prefijo de la sección ("SERIES-", "SERIES ", "PELÍCULAS |")
        if (section.isNotBlank()) {
            val pre = Regex("^" + Regex.escape(plain(section)) + "\\s*[-|:]?\\s*", RegexOption.IGNORE_CASE)
            val rest = plain(t).replace(pre, "")
            if (rest.length in 2 until plain(t).length) t = t.substring(t.length - rest.length).trim()
        }
        t = t.trim('-', ' ', '|')
        if (t.any { it.isLowerCase() }) return emoji + t
        val words = t.split(RX_NAMES_6).filter { it.isNotEmpty() }
        val out = words.mapIndexed { i, w ->
            val key = plain(w).lowercase(ES)
            val fixed = ACCENTS[key] ?: w.lowercase(ES)
            when {
                // Siglas y códigos: VIP, HD, 4K, TV, USA, HBO
                w.length <= 3 && key !in SMALL && key !in ACCENTS && w.none { it.isLowerCase() } && (w.length <= 2 || key !in WORDS3) -> w
                w.any { it.isDigit() } -> w
                i > 0 && key in SMALL -> fixed
                else -> fixed.replaceFirstChar { it.titlecase(ES) }
            }
        }
        // Solo la primera palabra con mayúscula, salvo siglas y nombres de marca conocidos
        val sentence = out.mapIndexed { i, w ->
            if (i == 0 || w.none { it.isLowerCase() } || plain(w).lowercase(ES) in BRANDS) w else w.lowercase(ES)
        }
        return emoji + sentence.joinToString(" ")
    }

    private val SMALL = setOf("de", "del", "la", "el", "los", "las", "y", "e", "en", "a", "con", "para", "por", "al", "o")
    private val WORDS3 = setOf("cine", "mas", "son", "fin", "pop", "rap", "sol", "mar", "luz", "paz", "rey", "sur", "vod", "kid", "kids", "top", "new", "hot", "gay")
    private val BRANDS = setOf("disney", "netflix", "marvel", "pixar", "dc", "hbo", "amazon", "prime", "apple", "paramount", "dreamworks",
        "nickelodeon", "cartoon", "network", "discovery", "star", "wars", "warner", "universal", "sony", "fox", "anime", "dragon", "ball",
        "colombia", "mexico", "méxico", "argentina", "españa", "espana", "chile", "peru", "perú", "venezuela", "ecuador", "latino", "latinos", "latam", "navidad")
    private val ACCENTS = mapOf(
        "accion" to "acción", "animacion" to "animación", "ficcion" to "ficción", "ultimos" to "últimos", "titulos" to "títulos",
        "musica" to "música", "belica" to "bélica", "belicas" to "bélicas", "peliculas" to "películas", "pelicula" to "película",
        "religion" to "religión", "mansion" to "mansión", "clasicos" to "clásicos", "clasicas" to "clásicas", "romanticas" to "románticas",
        "romantica" to "romántica", "policiaca" to "policíaca", "policiacas" to "policíacas", "fantasia" to "fantasía", "comedia" to "comedia",
        "documentales" to "documentales", "biografia" to "biografía", "biograficas" to "biográficas", "historicas" to "históricas",
        "historia" to "historia", "estrenos" to "estrenos", "tecnologia" to "tecnología", "educacion" to "educación", "informacion" to "información",
        "mexico" to "méxico", "espana" to "españa", "peru" to "perú", "panama" to "panamá", "cronicas" to "crónicas", "musicales" to "musicales",
        "telenovelas" to "telenovelas", "aventura" to "aventura", "suspenso" to "suspenso", "terror" to "terror", "drama" to "drama",
        "deportes" to "deportes", "noticias" to "noticias", "infantiles" to "infantiles", "variedad" to "variedad", "internacionales" to "internacionales",
        "coreanas" to "coreanas", "crimen" to "crimen", "misterio" to "misterio", "documental" to "documental", "series" to "series",
        "cine" to "cine", "agregados" to "agregados", "anadidos" to "añadidos", "ninos" to "niños", "dibujos" to "dibujos", "animados" to "animados",
        "catolico" to "católico", "catolicos" to "católicos", "cristiano" to "cristiano", "cristianas" to "cristianas", "turcas" to "turcas",
        "comedias" to "comedias", "accion" to "acción", "epico" to "épico", "epicas" to "épicas", "artes" to "artes", "marciales" to "marciales",
        "sabado" to "sábado", "familia" to "familia", "familiares" to "familiares", "navidenas" to "navideñas", "navidad" to "navidad",
    )

    private fun startsWithEmoji(s: String): Boolean {
        if (s.isEmpty()) return false
        val cp = s.codePointAt(0)
        return cp >= 0x2190 && !Character.isLetterOrDigit(cp)
    }

    /** Sin tildes, para comparar palabras clave. */
    private fun plain(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD)
        .replace(RX_NAMES_4, "")

    private fun flag(iso: String) = iso.uppercase().map { String(Character.toChars(0x1F1E6 + (it - 'A'))) }.joinToString("")

    /** Si el prefijo que se quitó era un país ("CO |", "MX:"), se usa su bandera. */
    private fun prefixFlag(raw: String): String? {
        val m = Regex("^\\s*([A-Za-z]{2,3})\\s*(?:[|│┃¦:»›]|\\s-\\s)").find(raw) ?: return null
        return CODES[m.groupValues[1].uppercase()]?.let(::flag)
    }

    private val CODES = mapOf(
        "CO" to "CO", "COL" to "CO", "MX" to "MX", "MEX" to "MX", "AR" to "AR", "ARG" to "AR", "ES" to "ES", "ESP" to "ES",
        "US" to "US", "USA" to "US", "PE" to "PE", "PER" to "PE", "CL" to "CL", "CHI" to "CL", "VE" to "VE", "VEN" to "VE",
        "EC" to "EC", "ECU" to "EC", "UY" to "UY", "URU" to "UY", "PY" to "PY", "PAR" to "PY", "BO" to "BO", "BOL" to "BO",
        "BR" to "BR", "BRA" to "BR", "CA" to "CA", "CAN" to "CA", "PA" to "PA", "CR" to "CR", "GT" to "GT", "HN" to "HN",
        "SV" to "SV", "NI" to "NI", "CU" to "CU", "DO" to "DO", "PR" to "PR", "IT" to "IT", "FR" to "FR", "DE" to "DE",
        "PT" to "PT", "UK" to "GB", "GB" to "GB",
    )

    /** País por nombre completo (palabra entera, sin tildes). */
    private val COUNTRIES = listOf(
        "COLOMBIA" to "CO", "MEXICO" to "MX", "ARGENTINA" to "AR", "ESPANA" to "ES", "ESTADOS UNIDOS" to "US", "USA" to "US",
        "PERU" to "PE", "CHILE" to "CL", "VENEZUELA" to "VE", "ECUADOR" to "EC", "URUGUAY" to "UY", "PARAGUAY" to "PY",
        "BOLIVIA" to "BO", "BRASIL" to "BR", "BRAZIL" to "BR", "CANADA" to "CA", "PANAMA" to "PA", "COSTA RICA" to "CR",
        "GUATEMALA" to "GT", "HONDURAS" to "HN", "EL SALVADOR" to "SV", "NICARAGUA" to "NI", "CUBA" to "CU",
        "REPUBLICA DOMINICANA" to "DO", "DOMINICANA" to "DO", "PUERTO RICO" to "PR", "ITALIA" to "IT", "FRANCIA" to "FR",
        "ALEMANIA" to "DE", "PORTUGAL" to "PT", "REINO UNIDO" to "GB",
    )

    /** Tema → emoji. Va en orden: lo más específico primero (BOXEO antes que DEPORTES). */
    private val TOPICS: List<Pair<List<String>, String>> = listOf(
        listOf("ADULT", "XXX", "+18", "18+") to "🔞",
        listOf("BOX", "BOXEO", "UFC", "WWE", "LUCHA", "PELEA", "MMA") to "🥊",
        listOf("TENIS", "TENNIS") to "🎾",
        listOf("NBA", "BALONCESTO", "BASKET") to "🏀",
        listOf("NFL", "FUTBOL AMERICANO") to "🏈",
        listOf("MLB", "BEISBOL", "BASEBALL") to "⚾",
        listOf("F1", "FORMULA 1", "MOTOR", "AUTOMOVIL", "NASCAR", "MOTO GP", "MOTOGP") to "🏎️",
        listOf("GOLF") to "⛳",
        listOf("CICLISMO") to "🚴",
        listOf("DEPORT", "SPORT", "FUTBOL", "SOCCER", "LIGA", "ESPN", "WIN", "COPA", "CHAMPIONS", "GOL") to "⚽",
        listOf("EVENTO", "PPV") to "🎟️",
        listOf("MUSIC", "RADIO", "CONCIERTO") to "🎵",
        listOf("NOTICI", "NEWS", "INFORMATIV") to "📰",
        listOf("INFANTIL", "KIDS", "NINOS", "ANIMADO", "CARTOON", "DIBUJOS") to "🧸",
        listOf("ANIME") to "🍥",
        listOf("DOCUMENTAL", "DOCU", "NATURALEZA", "HISTORIA", "DISCOVERY") to "🌍",
        listOf("RELIGI", "CRISTIAN", "CATOLIC", "EVANGEL", "IGLESIA", "FE") to "🙏",
        listOf("NOVELA") to "💕",
        listOf("COCINA", "GASTRONOM") to "🍳",
        listOf("CULTURA", "EDUCA") to "📚",
        listOf("NAVIDAD") to "🎄",
        listOf("TERROR", "HORROR", "MIEDO") to "👻",
        listOf("ACCION", "ACTION") to "💥",
        listOf("COMEDIA", "COMEDY", "HUMOR") to "😂",
        listOf("ROMANCE", "ROMANTIC") to "❤️",
        listOf("CIENCIA FICCION", "SCI-FI", "SCIFI", "FANTASIA") to "🚀",
        listOf("SUSPENSO", "THRILLER", "CRIMEN", "POLICIA") to "🔪",
        listOf("AVENTURA") to "🗺️",
        listOf("FAMILIA", "FAMILY") to "👨‍👩‍👧",
        listOf("GUERRA", "BELIC") to "🎖️",
        listOf("WESTERN", "OESTE") to "🤠",
        listOf("DRAMA") to "🎭",
        listOf("ESTRENO", "NUEV", "RECIENTE") to "🆕",
        listOf("24/7") to "🔁",
        listOf("4K", "UHD") to "🖥️",
        listOf("ENTRETEN", "VARIEDAD", "REALITY") to "🎭",
        listOf("CINE", "PELICULA", "MOVIE") to "🎬",
        listOf("SERIE") to "📺",
    )

    /** Clave al inicio de una palabra ("DEPORT" → "DEPORTES"); claves de 1–3 letras: palabra entera. */
    private fun word(key: String): Regex {
        val k = Regex.escape(key)
        return Regex(if (key.length <= 3) "(?<![A-Z0-9])$k(?![A-Z0-9])" else "(?<![A-Z0-9])$k")
    }
    private val TOPIC_RE by lazy { TOPICS.map { (keys, e) -> keys.map(::word) to e } }
    private val COUNTRY_RE by lazy { COUNTRIES.map { (n, iso) -> word(n) to iso } }

    private fun emojiFor(s: String): String? {
        TOPIC_RE.firstOrNull { (res, _) -> res.any { it.containsMatchIn(s) } }?.let { return it.second }
        COUNTRY_RE.firstOrNull { (re, _) -> re.containsMatchIn(s) }?.let { return flag(it.second) }
        return null
    }
}
