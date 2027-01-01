package dev.openstream.tv.data.transfer

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

sealed class TransferPayload {
    data class Xtream(
        val name: String,
        val serverUrl: String,
        val username: String,
        val password: String
    ) : TransferPayload()

    data class M3uUrl(
        val name: String,
        val m3uUrl: String,
        val epgUrl: String
    ) : TransferPayload()

    data class Stalker(
        val name: String,
        val portalUrl: String,
        val macAddress: String,
        val serialNumber: String = "",
        val deviceId: String = "",
        val deviceId2: String = "",
        val signature: String = "",
        val stbModel: String = "MAG250",
        val portalLogin: String = "",
        val portalPassword: String = ""
    ) : TransferPayload()
}

/**
 * Ephemeral LAN-only HTTP server allowing users to send Xtream Codes or M3U credentials from a
 * phone or PC browser straight to Android TV. Binds to a 4-digit port (2000–9999) and protects
 * access with a 6-digit numeric PIN checked in constant time with brute-force lockout:
 * - Scanning the QR code opens `/?t=XXXXXX` straight into the credentials form.
 * - Typing `http://IP:PORT` on a PC opens a clean 6-digit code prompt first.
 * Never logs credentials or PINs.
 */
class LocalSetupServer(
    private val defaultFrench: Boolean = Locale.getDefault().language.startsWith("fr"),
    private val ttlMs: Long = 10 * 60_000L,
    private val onPayload: (TransferPayload) -> Unit
) {

    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private val workers = Executors.newFixedThreadPool(4) { r ->
        Thread(r, "local-setup-http").apply { isDaemon = true }
    }
    private val running = AtomicBoolean(false)
    private val failedAttempts = AtomicInteger(0)

    val token: String = generateToken()
    var port: Int = 0
        private set

    fun start(): Int {
        if (running.get()) return port
        val ss = bindShortPort()
        serverSocket = ss
        port = ss.localPort
        running.set(true)
        val deadline = System.currentTimeMillis() + ttlMs
        acceptThread = Thread({
            while (running.get() && System.currentTimeMillis() < deadline) {
                val client = try {
                    ss.accept()
                } catch (_: SocketTimeoutException) {
                    continue
                } catch (_: Exception) {
                    break
                }
                try {
                    workers.execute { handleClient(client) }
                } catch (_: Exception) {
                    runCatching { client.close() }
                }
            }
            stop()
        }, "local-setup-accept").apply {
            isDaemon = true
            start()
        }
        return port
    }

    /** Short address for typing manually in a PC or phone browser (`http://192.168.1.42:4821`). */
    fun shortUrlFor(ip: String): String = "http://$ip:$port"

    /** Full URL embedded in the QR code so scanning skips the 6-digit PIN prompt. */
    fun urlFor(ip: String): String = "http://$ip:$port/?t=$token"

    /** Displays the 6-digit PIN grouped as `123 456` for easy reading from a TV screen. */
    fun formattedToken(): String = "${token.substring(0, 3)} ${token.substring(3, 6)}"

    fun stop() {
        if (!running.getAndSet(false)) return
        runCatching { serverSocket?.close() }
        serverSocket = null
        workers.shutdownNow()
        runCatching { workers.awaitTermination(500, TimeUnit.MILLISECONDS) }
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 10_000
            val input = BufferedInputStream(s.getInputStream(), 8192)
            val output = s.getOutputStream()

            val headerBytes = readUntilHeadersEnd(input, MAX_HEADER_BYTES) ?: run {
                writeResponse(output, 400, "Bad Request", "text/plain; charset=utf-8", "Bad request")
                return
            }
            val headerText = String(headerBytes, StandardCharsets.ISO_8859_1)
            val lines = headerText.split("\r\n")
            if (lines.isEmpty()) return
            val requestParts = lines[0].split(" ")
            if (requestParts.size < 2) {
                writeResponse(output, 400, "Bad Request", "text/plain; charset=utf-8", "Bad request")
                return
            }
            val method = requestParts[0].uppercase(Locale.ROOT)
            val target = requestParts[1]
            val path = target.substringBefore('?')
            val query = parseQuery(target.substringAfter('?', ""))

            val headers = HashMap<String, String>()
            for (i in 1 until lines.size) {
                val idx = lines[i].indexOf(':')
                if (idx > 0) {
                    headers[lines[i].substring(0, idx).trim().lowercase(Locale.ROOT)] =
                        lines[i].substring(idx + 1).trim()
                }
            }
            val fr = headers["accept-language"]?.lowercase(Locale.ROOT)?.startsWith("fr") ?: defaultFrench

            when {
                method == "GET" && path == "/" -> {
                    if (isLocked()) {
                        writeResponse(output, 429, "Too Many Requests", "text/html; charset=utf-8", lockedHtml(fr))
                        return
                    }
                    val supplied = query["t"]
                    if (supplied.isNullOrBlank()) {
                        // Manual browser entry (e.g. PC): ask for the 6-digit code shown on TV.
                        writeResponse(output, 200, "OK", "text/html; charset=utf-8", pinHtml(fr, null))
                        return
                    }
                    if (!verifyAndTrackToken(supplied)) {
                        val code = if (isLocked()) 429 else 403
                        val html = if (isLocked()) lockedHtml(fr) else pinHtml(
                            fr,
                            if (fr) "Code invalide. Vérifiez le code à 6 chiffres affiché sur la TV." else "Invalid code. Check the 6-digit code shown on your TV."
                        )
                        writeResponse(output, code, if (code == 429) "Too Many Requests" else "Forbidden", "text/html; charset=utf-8", html)
                        return
                    }
                    writeResponse(output, 200, "OK", "text/html; charset=utf-8", formHtml(token, fr))
                }
                method == "POST" && path == "/submit" -> {
                    if (isLocked()) {
                        writeResponse(output, 429, "Too Many Requests", "text/html; charset=utf-8", lockedHtml(fr))
                        return
                    }
                    val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
                    if (contentLength < 0 || contentLength > MAX_BODY_BYTES) {
                        writeResponse(output, 413, "Payload Too Large", "text/plain; charset=utf-8", "Payload too large")
                        return
                    }
                    val bodyBytes = readExact(input, contentLength) ?: run {
                        writeResponse(output, 400, "Bad Request", "text/plain; charset=utf-8", "Incomplete body")
                        return
                    }
                    val form = parseFormEncoded(String(bodyBytes, StandardCharsets.UTF_8))
                    val suppliedToken = query["t"] ?: form["t"]
                    if (!verifyAndTrackToken(suppliedToken)) {
                        val code = if (isLocked()) 429 else 403
                        val msg = if (isLocked()) {
                            if (fr) "Trop de tentatives. Fermez et rouvrez la fenêtre sur la TV." else "Too many attempts. Close and reopen the dialog on your TV."
                        } else {
                            if (fr) "Code invalide." else "Invalid code."
                        }
                        writeResponse(output, code, if (code == 429) "Too Many Requests" else "Forbidden", "text/html; charset=utf-8", errorHtml(fr, msg))
                        return
                    }
                    val payload = parsePayload(form)
                    if (payload == null) {
                        writeResponse(output, 400, "Bad Request", "text/html; charset=utf-8", errorHtml(fr, if (fr) "Veuillez remplir tous les champs requis." else "Please fill in all required fields."))
                        return
                    }
                    writeResponse(output, 200, "OK", "text/html; charset=utf-8", successHtml(fr))
                    onPayload(payload)
                }
                method == "GET" && path == "/favicon.ico" -> {
                    writeResponse(output, 204, "No Content", "text/plain", "")
                }
                path == "/" || path == "/submit" -> {
                    writeResponse(output, 405, "Method Not Allowed", "text/plain; charset=utf-8", "Method not allowed")
                }
                else -> {
                    writeResponse(output, 404, "Not Found", "text/plain; charset=utf-8", "Not found")
                }
            }
        }
    }

    private fun isLocked(): Boolean = failedAttempts.get() >= MAX_FAILED_ATTEMPTS

    private fun verifyAndTrackToken(supplied: String?): Boolean {
        if (isLocked()) return false
        val ok = validToken(supplied)
        if (!ok) {
            failedAttempts.incrementAndGet()
        } else {
            failedAttempts.set(0)
        }
        return ok
    }

    private fun validToken(supplied: String?): Boolean {
        if (supplied.isNullOrBlank()) return false
        val cleaned = supplied.trim().replace(" ", "").replace("-", "")
        val expectedBytes = token.toByteArray(StandardCharsets.UTF_8)
        val actualBytes = cleaned.toByteArray(StandardCharsets.UTF_8)
        return MessageDigest.isEqual(expectedBytes, actualBytes)
    }

    private fun writeResponse(
        out: OutputStream,
        code: Int,
        reason: String,
        contentType: String,
        body: String
    ) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
            append("Content-Type: ").append(contentType).append("\r\n")
            append("Content-Length: ").append(bytes.size).append("\r\n")
            append("Cache-Control: no-store\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("X-Frame-Options: DENY\r\n")
            append("Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; form-action 'self'\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(header.toByteArray(StandardCharsets.ISO_8859_1))
        if (bytes.isNotEmpty()) out.write(bytes)
        out.flush()
    }

    companion object {
        private const val MAX_HEADER_BYTES = 8192
        private const val MAX_BODY_BYTES = 16384
        private const val MAX_FAILED_ATTEMPTS = 10
        private const val MIN_SHORT_PORT = 2000
        private const val MAX_SHORT_PORT = 9999
        private const val TOKEN_LENGTH = 6

        fun generateToken(): String {
            val code = SecureRandom().nextInt(1_000_000)
            return String.format(Locale.US, "%0${TOKEN_LENGTH}d", code)
        }

        private fun bindShortPort(): ServerSocket {
            val rng = SecureRandom()
            val span = MAX_SHORT_PORT - MIN_SHORT_PORT + 1
            repeat(40) {
                val candidate = MIN_SHORT_PORT + rng.nextInt(span)
                try {
                    return ServerSocket(candidate).apply {
                        soTimeout = 1000
                        reuseAddress = true
                    }
                } catch (_: Exception) {
                    // Port already in use — try another 4-digit port.
                }
            }
            return ServerSocket(0).apply {
                soTimeout = 1000
                reuseAddress = true
            }
        }

        fun detectLanAddresses(): List<String> {
            val preferred = ArrayList<String>()
            val others = ArrayList<String>()
            try {
                val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
                while (interfaces.hasMoreElements()) {
                    val nif = interfaces.nextElement()
                    if (!nif.isUp || nif.isLoopback || nif.isVirtual) continue
                    val nName = nif.name.lowercase(Locale.ROOT)
                    if (nName.startsWith("tun") || nName.startsWith("ppp") || nName.startsWith("docker")) continue
                    val addrs = nif.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                            val ip = addr.hostAddress ?: continue
                            if (nName.startsWith("wlan") || nName.startsWith("eth") || nName.startsWith("en")) {
                                preferred.add(ip)
                            } else {
                                others.add(ip)
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                // Ignore restricted interface queries and return whatever was collected.
            }
            return (preferred + others).distinct()
        }

        fun parseQuery(raw: String): Map<String, String> = parseFormEncoded(raw)

        fun parseFormEncoded(raw: String): Map<String, String> {
            if (raw.isBlank()) return emptyMap()
            val out = LinkedHashMap<String, String>()
            for (pair in raw.split('&')) {
                if (pair.isEmpty()) continue
                val eq = pair.indexOf('=')
                val k = if (eq >= 0) pair.substring(0, eq) else pair
                val v = if (eq >= 0) pair.substring(eq + 1) else ""
                val dk = runCatching { URLDecoder.decode(k, "UTF-8") }.getOrDefault(k)
                val dv = runCatching { URLDecoder.decode(v, "UTF-8") }.getOrDefault(v)
                out[dk] = dv
            }
            return out
        }

        fun parsePayload(form: Map<String, String>): TransferPayload? {
            val mode = form["mode"]?.lowercase(Locale.ROOT) ?: "xtream"
            val name = form["name"]?.trim().orEmpty().take(120)
            return when (mode) {
                "m3u" -> {
                    val url = form["m3u_url"]?.trim().orEmpty().take(1024)
                    val epg = form["epg_url"]?.trim().orEmpty().take(1024)
                    if (url.isEmpty()) null else TransferPayload.M3uUrl(name, url, epg)
                }
                "stalker" -> {
                    val portal = form["portal_url"]?.trim().orEmpty().take(512)
                    val mac = form["mac"]?.trim().orEmpty().take(32)
                    val sn = form["sn"]?.trim().orEmpty().take(128)
                    val devId = form["device_id"]?.trim().orEmpty().take(128)
                    val devId2 = form["device_id2"]?.trim().orEmpty().take(128)
                    val sig = form["signature"]?.trim().orEmpty().take(256)
                    val stbModel = form["stb_model"]?.trim().orEmpty().ifBlank { "MAG250" }.take(32)
                    val portalLogin = form["portal_login"]?.trim().orEmpty().take(128)
                    val portalPassword = form["portal_password"].orEmpty().take(128)
                    if (portal.isEmpty() || mac.isEmpty()) null
                    else TransferPayload.Stalker(name, portal, mac, sn, devId, devId2, sig, stbModel, portalLogin, portalPassword)
                }
                else -> {
                    val server = form["server"]?.trim().orEmpty().take(512)
                    val user = form["username"]?.trim().orEmpty().take(256)
                    val pass = form["password"]?.trim().orEmpty().take(256)
                    if (server.isEmpty() || user.isEmpty() || pass.isEmpty()) null
                    else TransferPayload.Xtream(name, server, user, pass)
                }
            }
        }

        private fun readUntilHeadersEnd(input: BufferedInputStream, maxBytes: Int): ByteArray? {
            val out = ByteArrayOutputStream(512)
            var matched = 0
            while (out.size() < maxBytes) {
                val b = input.read()
                if (b < 0) return null
                out.write(b)
                matched = when {
                    (matched == 0 || matched == 2) && b == '\r'.code -> matched + 1
                    (matched == 1 || matched == 3) && b == '\n'.code -> matched + 1
                    b == '\r'.code -> 1
                    else -> 0
                }
                if (matched == 4) return out.toByteArray()
            }
            return null
        }

        private fun readExact(input: BufferedInputStream, length: Int): ByteArray? {
            if (length == 0) return ByteArray(0)
            val buf = ByteArray(length)
            var offset = 0
            while (offset < length) {
                val r = input.read(buf, offset, length - offset)
                if (r < 0) return null
                offset += r
            }
            return buf
        }

        private fun escAttr(s: String): String =
            s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;")

        private fun pageShell(title: String, body: String): String = """<!doctype html>
<html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>${escAttr(title)}</title>
<style>
*{box-sizing:border-box}
body{margin:0;padding:20px;font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;background:#090E1A;color:#F8FAFC;min-height:100vh;display:flex;align-items:center;justify-content:center}
.card{width:100%;max-width:440px;background:#11182C;border:1px solid #232F4D;border-radius:16px;padding:24px;box-shadow:0 18px 40px rgba(0,0,0,.45)}
h1{margin:0 0 4px;font-size:21px;color:#fff}
.sub{margin:0 0 18px;font-size:13px;color:#94A3B8}
.tabs{display:flex;gap:8px;margin-bottom:16px}
.tab{flex:1;padding:10px;border-radius:8px;border:1px solid #2A385C;background:#0B1222;color:#CBD5E1;font-weight:600;font-size:13px;cursor:pointer}
.tab.active{background:#615DFC;border-color:#615DFC;color:#fff}
label{display:block;font-size:12px;color:#CBD5E1;margin:12px 0 5px;font-weight:600}
input{width:100%;padding:12px;border-radius:8px;border:1px solid #2A385C;background:#0B1222;color:#fff;font-size:15px}
input:focus{outline:none;border-color:#7C6CFF}
.btn{width:100%;margin-top:20px;padding:14px;border:0;border-radius:8px;background:#615DFC;color:#fff;font-size:15px;font-weight:700;cursor:pointer}
.btn:active{opacity:.9}
.ok{color:#34D399;font-size:40px;text-align:center;margin-bottom:8px}
.err{color:#FB7185;font-size:14px}
.hide{display:none}
.foot{margin-top:16px;text-align:center;font-size:11px;color:#64748B}
</style></head><body><div class="card">$body</div></body></html>"""

        private fun pinHtml(fr: Boolean, errorMsg: String?): String {
            val title = "IPTV Wiser Pro"
            val sub = if (fr) "Entrez le code à 6 chiffres affiché sur votre TV" else "Enter the 6-digit code shown on your TV"
            val lCode = if (fr) "Code à 6 chiffres" else "6-digit code"
            val lBtn = if (fr) "Continuer" else "Continue"
            val foot = if (fr) "Connexion locale directe sur votre Wi-Fi · rien n'est envoyé sur Internet." else "Direct local Wi-Fi transfer · nothing leaves your network."
            val errBlock = if (!errorMsg.isNullOrBlank()) "<p class=\"err\" style=\"margin:10px 0 0\">${escAttr(errorMsg)}</p>" else ""
            val body = """
<h1>$title</h1>
<p class="sub">$sub</p>
<form method="get" action="/">
  <label for="t">$lCode</label>
  <input id="t" name="t" type="text" inputmode="numeric" pattern="[0-9\s\-]{6,9}" maxlength="9" autocomplete="one-time-code" placeholder="123456" style="font-size:24px;letter-spacing:6px;text-align:center;font-weight:700" autofocus required>
  $errBlock
  <button type="submit" class="btn">$lBtn</button>
</form>
<div class="foot">$foot</div>"""
            return pageShell(title, body)
        }

        private fun lockedHtml(fr: Boolean): String {
            val msg = if (fr) "Trop de tentatives. Fermez et rouvrez la fenêtre sur la TV pour obtenir un nouveau code." else "Too many attempts. Close and reopen the dialog on your TV to get a new code."
            return errorHtml(fr, msg)
        }

        private fun formHtml(token: String, fr: Boolean): String {
            val title = "IPTV Wiser Pro"
            val sub = if (fr) "Envoyez vos identifiants directement sur votre TV" else "Send your playlist credentials straight to your TV"
            val lName = if (fr) "Nom de la playlist (optionnel)" else "Playlist name (optional)"
            val lServer = if (fr) "URL du serveur" else "Server URL"
            val lUser = if (fr) "Nom d'utilisateur" else "Username"
            val lPass = if (fr) "Mot de passe" else "Password"
            val lM3u = if (fr) "URL M3U / M3U8" else "M3U / M3U8 URL"
            val lEpg = if (fr) "URL EPG (optionnel)" else "EPG URL (optional)"
            val lPortal = if (fr) "URL du portail" else "Portal URL"
            val lMac = if (fr) "Adresse MAC" else "MAC address"
            val lSn = if (fr) "Numéro de série (optionnel)" else "Serial number (optional)"
            val lDev = if (fr) "Device ID (optionnel)" else "Device ID (optional)"
            val lDev2 = if (fr) "Device ID 2 (optionnel)" else "Device ID 2 (optional)"
            val lSig = if (fr) "Signature (optionnel)" else "Signature (optional)"
            val lStb = if (fr) "Modèle STB" else "STB model"
            val lPLogin = if (fr) "Identifiant portail (optionnel, hybride)" else "Portal login (optional, hybrid)"
            val lPPass = if (fr) "Mot de passe portail (optionnel, hybride)" else "Portal password (optional, hybrid)"
            val lSend = if (fr) "Envoyer sur la TV" else "Send to TV"
            val foot = if (fr) "Connexion locale directe sur votre Wi-Fi · rien n'est envoyé sur Internet." else "Direct local Wi-Fi transfer · nothing leaves your network."
            val body = """
<h1>$title</h1>
<p class="sub">$sub</p>
<div class="tabs">
  <button type="button" class="tab active" id="t-xt" onclick="setMode('xtream')">Xtream Codes</button>
  <button type="button" class="tab" id="t-m3u" onclick="setMode('m3u')">M3U URL</button>
  <button type="button" class="tab" id="t-st" onclick="setMode('stalker')">MAG / Stalker</button>
</div>
<form method="post" action="/submit">
  <input type="hidden" name="t" value="${escAttr(token)}">
  <input type="hidden" name="mode" id="mode" value="xtream">
  <label for="name">$lName</label>
  <input id="name" name="name" type="text" autocomplete="off" placeholder="IPTV Salon">
  <div id="g-xtream">
    <label for="server">$lServer</label>
    <input id="server" name="server" type="text" inputmode="url" autocomplete="off" autocapitalize="none" autocorrect="off" spellcheck="false" placeholder="http://server.example:8080" required>
    <label for="username">$lUser</label>
    <input id="username" name="username" type="text" autocomplete="off" autocapitalize="none" required>
    <label for="password">$lPass</label>
    <input id="password" name="password" type="password" autocomplete="off" required>
  </div>
  <div id="g-m3u" class="hide">
    <label for="m3u_url">$lM3u</label>
    <input id="m3u_url" name="m3u_url" type="url" inputmode="url" autocomplete="off" placeholder="http://server.example/playlist.m3u">
    <label for="epg_url">$lEpg</label>
    <input id="epg_url" name="epg_url" type="url" inputmode="url" autocomplete="off" placeholder="http://server.example/epg.xml">
  </div>
  <div id="g-stalker" class="hide">
    <label for="portal_url">$lPortal</label>
    <input id="portal_url" name="portal_url" type="text" inputmode="url" autocomplete="off" autocapitalize="none" autocorrect="off" spellcheck="false" placeholder="http://portal.example:8080/c/">
    <label for="mac">$lMac</label>
    <input id="mac" name="mac" type="text" autocomplete="off" autocapitalize="characters" placeholder="00:1A:79:XX:XX:XX">
    <label for="sn">$lSn</label>
    <input id="sn" name="sn" type="text" autocomplete="off">
    <label for="device_id">$lDev</label>
    <input id="device_id" name="device_id" type="text" autocomplete="off">
    <label for="device_id2">$lDev2</label>
    <input id="device_id2" name="device_id2" type="text" autocomplete="off">
    <label for="signature">$lSig</label>
    <input id="signature" name="signature" type="text" autocomplete="off">
    <label for="stb_model">$lStb</label>
    <select id="stb_model" name="stb_model" style="width:100%;padding:12px;border-radius:8px;border:1px solid #2A385C;background:#0B1222;color:#fff;font-size:15px">
      <option value="MAG250" selected>MAG250</option>
      <option value="MAG254">MAG254</option>
      <option value="MAG322">MAG322</option>
      <option value="MAG424">MAG424</option>
      <option value="MAG524">MAG524</option>
    </select>
    <label for="portal_login">$lPLogin</label>
    <input id="portal_login" name="portal_login" type="text" autocomplete="off">
    <label for="portal_password">$lPPass</label>
    <input id="portal_password" name="portal_password" type="password" autocomplete="off">
  </div>
  <button type="submit" class="btn">$lSend</button>
</form>
<div class="foot">$foot</div>
<script>
function setMode(m){
  document.getElementById('mode').value=m;
  var xt=(m==='xtream'), m3=(m==='m3u'), st=(m==='stalker');
  document.getElementById('t-xt').className='tab'+(xt?' active':'');
  document.getElementById('t-m3u').className='tab'+(m3?' active':'');
  document.getElementById('t-st').className='tab'+(st?' active':'');
  document.getElementById('g-xtream').className=xt?'':'hide';
  document.getElementById('g-m3u').className=m3?'':'hide';
  document.getElementById('g-stalker').className=st?'':'hide';
  document.getElementById('server').required=xt;
  document.getElementById('username').required=xt;
  document.getElementById('password').required=xt;
  document.getElementById('m3u_url').required=m3;
  document.getElementById('portal_url').required=st;
  document.getElementById('mac').required=st;
}
</script>"""
            return pageShell(title, body)
        }

        private fun successHtml(fr: Boolean): String {
            val h = if (fr) "Identifiants envoyés !" else "Credentials sent!"
            val p = if (fr) "La connexion démarre sur votre TV. Vous pouvez fermer cette page." else "Sign-in is starting on your TV. You can close this page now."
            return pageShell("IPTV Wiser Pro", "<div class=\"ok\">&#10003;</div><h1>$h</h1><p class=\"sub\">$p</p>")
        }

        private fun errorHtml(fr: Boolean, msg: String): String {
            val h = if (fr) "Erreur" else "Error"
            return pageShell("IPTV Wiser Pro", "<h1>$h</h1><p class=\"err\">${escAttr(msg)}</p>")
        }
    }
}
