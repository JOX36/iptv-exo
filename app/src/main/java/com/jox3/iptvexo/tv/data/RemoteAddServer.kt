package com.jox3.iptvexo.tv.data

import android.graphics.Bitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.concurrent.Executors

/**
 * Mini servidor web dentro de la app para agregar la cuenta desde el celular
 * (traído de JOX3 Verifier).
 *
 * El TV muestra un QR con http://IP-LOCAL:PUERTO/?k=CLAVE. El celular (en la misma
 * red WiFi) abre esa página y pega el enlace de la lista o escribe servidor, usuario
 * y contraseña. La clave aleatoria evita que otro equipo de la red envíe cosas.
 * Se apaga solo a los 15 min. [onReceived] se llama desde un hilo de fondo.
 */
class RemoteAddServer(private val onReceived: (List<Account>) -> Unit) {

    private var server: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()
    @Volatile private var running = false
    private var stopAt = 0L
    val key: String = ByteArray(6).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    var url: String = ""; private set

    /** Inicia el servidor y devuelve la dirección para el QR (o "" si no hay red local). */
    fun start(): String {
        if (running) return url
        val ip = localIp() ?: return ""
        val ss = ServerSocket()
        ss.reuseAddress = true
        var bound = false
        for (port in listOf(8765, 8766, 8767, 8780, 0)) {
            try { ss.bind(InetSocketAddress(port)); bound = true; break } catch (e: Exception) { }
        }
        if (!bound) return ""
        server = ss
        running = true
        stopAt = System.currentTimeMillis() + 15 * 60_000L
        url = "http://$ip:${ss.localPort}/?k=$key"
        pool.execute { acceptLoop(ss) }
        return url
    }

    fun stop() {
        running = false
        try { server?.close() } catch (e: Exception) { }
        server = null
    }

    private fun acceptLoop(ss: ServerSocket) {
        ss.soTimeout = 5000
        while (running) {
            if (System.currentTimeMillis() > stopAt) { stop(); break }
            try {
                val s = ss.accept()
                pool.execute { handle(s) }
            } catch (e: java.net.SocketTimeoutException) {
            } catch (e: Exception) { if (running) continue else break }
        }
    }

    private fun handle(sock: Socket) {
        sock.use { s ->
            try {
                s.soTimeout = 10_000
                val input = s.getInputStream()
                val head = readHead(input) ?: return
                val lines = head.split("\r\n")
                val parts = lines.first().split(" ")
                if (parts.size < 2) return
                val method = parts[0]
                val path = parts[1]
                val headers = lines.drop(1).mapNotNull { l -> l.indexOf(':').takeIf { it > 0 }?.let { l.substring(0, it).trim().lowercase() to l.substring(it + 1).trim() } }.toMap()
                val query = params(path.substringAfter('?', ""))
                val out = s.getOutputStream()
                fun send(code: Int, type: String, body: String) {
                    val bytes = body.toByteArray(Charsets.UTF_8)
                    val status = when (code) { 200 -> "OK"; 403 -> "Forbidden"; 404 -> "Not Found"; else -> "Bad Request" }
                    out.write("HTTP/1.1 $code $status\r\nContent-Type: $type; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n".toByteArray())
                    out.write(bytes); out.flush()
                }
                val route = path.substringBefore('?')
                when {
                    method == "GET" && route == "/" -> {
                        if (query["k"] != key) send(403, "text/html", page("El enlace venció o no es válido. Vuelve a escanear el código del TV.", false))
                        else send(200, "text/html", page("", true))
                    }
                    method == "POST" && route == "/add" -> {
                        val len = (headers["content-length"] ?: "0").toIntOrNull()?.coerceIn(0, 200_000) ?: 0
                        val body = String(readN(input, len), Charsets.UTF_8)
                        val form = params(body)
                        if (form["k"] != key) { send(403, "application/json", """{"ok":false,"msg":"Código vencido: vuelve a escanear el QR del TV"}"""); return }
                        val found = mutableListOf<Account>()
                        (form["links"] ?: "").split('\n', '\r', ' ').map { it.trim() }.filter { it.startsWith("http", true) }.distinct().take(10).forEach {
                            XtreamApi.parseLogin(it, "", "")?.let(found::add)
                        }
                        val host = form["host"]?.trim().orEmpty(); val user = form["user"]?.trim().orEmpty(); val pass = form["pass"]?.trim().orEmpty()
                        if (host.isNotEmpty()) XtreamApi.parseLogin(host, user, pass)?.let(found::add)
                        val accs = found.distinctBy { it.key }
                        if (accs.isEmpty()) { send(400, "application/json", """{"ok":false,"msg":"No encontré una cuenta. Pega el enlace completo de tu lista (get.php?username=…&password=…) o completa los tres datos."}"""); return }
                        onReceived(accs)
                        send(200, "application/json", """{"ok":true,"msg":"Enviado al TV. Mira la pantalla: la app entra sola con tu cuenta."}""")
                    }
                    // Archivo .m3u elegido en el celular (súper lista de JOX3 Verifier)
                    method == "POST" && route == "/m3u" -> {
                        if (query["k"] != key) { send(403, "application/json", """{"ok":false,"msg":"Código vencido: vuelve a escanear el QR del TV"}"""); return }
                        s.soTimeout = 120_000
                        // El celular la manda comprimida (gzip) cuando puede: las súper listas pesan mucho
                        val len = (headers["content-length"] ?: "").toIntOrNull() ?: -1
                        val maxBody = 40 * 1024 * 1024
                        if (len > maxBody) { send(400, "application/json", """{"ok":false,"msg":"El archivo es demasiado grande para enviarlo (${len / 1_048_576} MB)"}"""); return }
                        val body = if (len >= 0) readN(input, len) else readAll(input, maxBody)
                        val bytes = if (query["z"] == "1") runCatching {
                            java.util.zip.GZIPInputStream(body.inputStream()).use { gz -> readAll(gz, 120 * 1024 * 1024) }
                        }.getOrNull() ?: ByteArray(0) else body
                        if (bytes.isEmpty()) { send(400, "application/json", """{"ok":false,"msg":"El archivo llegó vacío (0 bytes): el que está en el celular no tiene nada adentro. Vuelve a guardar la súper lista desde JOX3 Verifier."}"""); return }
                        val text = String(bytes, Charsets.UTF_8).removePrefix("\uFEFF")
                        val name = (query["n"] ?: "").substringBeforeLast('.').replace(Regex("_\\d{4}-\\d{2}-\\d{2}$"), "").replace('_', ' ').trim()
                        val acc = M3uLists.save(name.ifBlank { "Mi lista" }, text)
                        if (acc == null) { send(400, "application/json", """{"ok":false,"msg":"Ese archivo no tiene canales de una lista .m3u"}"""); return }
                        val (n, g) = M3uLists.preview(text) ?: (0 to 0)
                        onReceived(listOf(acc))
                        send(200, "application/json", """{"ok":true,"msg":"Lista enviada al TV: $n canales en $g categorías."}""")
                    }
                    else -> send(404, "text/plain", "No encontrado")
                }
            } catch (e: Exception) { }
        }
    }

    private fun readHead(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        var last4 = 0
        while (buf.size() < 16_384) {
            val b = input.read(); if (b < 0) return null
            buf.write(b)
            last4 = (last4 shl 8) or b
            if (last4 == 0x0D0A0D0A) return buf.toString("UTF-8")
        }
        return null
    }

    /** Lee hasta que se acaba (o hasta [max] bytes). */
    private fun readAll(input: InputStream, max: Int): ByteArray {
        val out = ByteArrayOutputStream(); val buf = ByteArray(64 * 1024)
        while (out.size() < max) { val r = input.read(buf); if (r < 0) break; out.write(buf, 0, r) }
        return out.toByteArray()
    }

    private fun readN(input: InputStream, n: Int): ByteArray {
        val out = ByteArray(n); var off = 0
        while (off < n) { val r = input.read(out, off, n - off); if (r < 0) break; off += r }
        return if (off == n) out else out.copyOf(off)
    }

    private fun params(s: String): Map<String, String> =
        s.split('&').filter { it.isNotEmpty() }.associate {
            val k = it.substringBefore('='); val v = it.substringAfter('=', "")
            URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v, "UTF-8")
        }

    private fun page(error: String, form: Boolean): String {
        val k = key
        val formHtml = """
<p>Pega el enlace de tu lista (M3U o Xtream). La app del TV entra sola con esa cuenta.</p>
<form id="f"><input type="hidden" name="k" value="$k">
<label for="links">Enlace de la lista</label><textarea id="links" name="links" placeholder="http://servidor:8080/get.php?username=…&amp;password=…"></textarea>
<details><summary>O escribe servidor, usuario y contraseña</summary>
<label for="host">Servidor</label><input id="host" name="host" placeholder="http://servidor:8080" autocapitalize="off">
<label for="user">Usuario</label><input id="user" name="user" autocapitalize="off">
<label for="pass">Contraseña</label><input id="pass" name="pass" autocapitalize="off"></details>
<button type="submit">Enviar al TV</button></form>
<label for="file" style="margin-top:26px">O envía un archivo .m3u (por ejemplo, tu súper lista de JOX3 Verifier)</label>
<input type="file" id="file" accept=".m3u,.m3u8,audio/x-mpegurl,text/plain,*/*">
<button type="button" id="up">Enviar archivo al TV</button>
<div id="m" class="msg"></div>
<script>
document.getElementById('f').onsubmit=async e=>{e.preventDefault();const m=document.getElementById('m'),b=e.target.querySelector('button');b.disabled=true;b.textContent='Enviando…';
try{const r=await fetch('/add',{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},body:new URLSearchParams(new FormData(e.target)).toString()});const j=await r.json();m.className='msg '+(j.ok?'ok':'err');m.textContent=j.msg;if(j.ok){e.target.reset();}}
catch(x){m.className='msg err';m.textContent='No se pudo enviar. Revisa que el celular esté en la misma red WiFi que el TV.';}
b.disabled=false;b.textContent='Enviar al TV';};
document.getElementById('up').onclick=async()=>{const f=document.getElementById('file').files[0],m=document.getElementById('m'),b=document.getElementById('up');
if(!f){m.className='msg err';m.textContent='Primero elige el archivo .m3u';return;}
if(f.size===0){m.className='msg err';m.textContent='Ese archivo está vacío en el celular (0 bytes): no tiene canales. Vuelve a guardar la súper lista desde JOX3 Verifier y elígela otra vez.';return;}
b.disabled=true;b.textContent='Enviando…';
try{let body=f,z=0;
if(window.CompressionStream){body=await new Response(f.stream().pipeThrough(new CompressionStream('gzip'))).blob();z=1;}
m.className='msg ok';m.textContent='Enviando '+(f.size/1048576).toFixed(1)+' MB…';
const r=await fetch('/m3u?k=$k&z='+z+'&n='+encodeURIComponent(f.name),{method:'POST',headers:{'Content-Type':'application/octet-stream'},body});const j=await r.json();m.className='msg '+(j.ok?'ok':'err');m.textContent=j.msg;}
catch(x){m.className='msg err';m.textContent='No se pudo enviar. Revisa que el celular esté en la misma red WiFi que el TV.';}
b.disabled=false;b.textContent='Enviar archivo al TV';};
</script>"""
        val content = if (form) formHtml else "<div class='msg err'>" + error + "</div>"
        return """<!doctype html><html lang="es"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>JOX3 TV · Enviar cuenta</title><style>
*{box-sizing:border-box}body{margin:0;background:#05101C;color:#E6F2FF;font:16px/1.45 system-ui,Roboto,sans-serif;padding:22px 18px}
h1{font-size:22px;margin:4px 0 6px}p{color:#7F9CB6;margin:0 0 18px;font-size:14.5px}
label{display:block;font-size:13px;color:#7F9CB6;margin:14px 0 6px}
textarea,input{width:100%;background:#0A1828;border:1px solid #1B3550;border-radius:12px;color:#E6F2FF;padding:12px 14px;font:inherit;font-size:15px}
textarea{min-height:120px;word-break:break-all}
button{width:100%;height:52px;margin-top:20px;border:0;border-radius:14px;background:#00D4FF;color:#03202C;font-weight:800;font-size:16px}
details{margin-top:18px;background:#0A1828;border:1px solid #1B3550;border-radius:12px;padding:6px 14px 14px}summary{padding:8px 0;color:#00D4FF;font-weight:650}
.msg{margin-top:16px;padding:12px 14px;border-radius:12px;display:none}.ok{display:block;background:rgba(46,229,157,.14);color:#2EE59D}.err{display:block;background:rgba(255,59,78,.14);color:#FF3B4E}
</style></head><body>
<h1>Enviar cuenta al TV</h1>
$content
</body></html>"""
    }

    companion object {
        /** IP de la red local (WiFi o cable), no la de datos móviles. */
        fun localIp(): String? {
            return try {
                val all = NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
                val addrs = all.sortedBy { n -> when { n.name.startsWith("wlan") -> 0; n.name.startsWith("eth") -> 1; else -> 2 } }
                    .flatMap { it.inetAddresses.toList() }
                    .filterIsInstance<Inet4Address>()
                addrs.firstOrNull { it.isSiteLocalAddress }?.hostAddress
            } catch (e: Exception) { null }
        }

        /** Código QR como imagen (blanco y negro). */
        fun qrBitmap(text: String, size: Int = 360): Bitmap {
            val hints = mapOf(EncodeHintType.MARGIN to 1, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M)
            val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
            val px = IntArray(size * size) { i -> if (m[i % size, i / size]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
            return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
        }
    }
}
