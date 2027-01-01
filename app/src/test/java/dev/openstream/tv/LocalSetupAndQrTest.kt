package dev.openstream.tv

import android.graphics.Bitmap
import dev.openstream.tv.data.transfer.LocalSetupServer
import dev.openstream.tv.data.transfer.TransferPayload
import dev.openstream.tv.ui.common.QrCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LocalSetupAndQrTest {

    @Test
    fun qrCodeEncodesVersions1Through6AndSavesPngs() {
        val samples = listOf(
            "v1" to "http://a.b",
            "v2" to "http://10.0.0.5:9000/",
            "v3" to "http://192.168.1.42:43217/?t=ABCD2345EFGH",
            "v4" to "http://192.168.123.123:54321/?t=ABCDEFGHJKLMNPQR&x=123456",
            "v5" to "http://192.168.123.123:54321/?t=ABCDEFGHJKLMNPQRSTUVWXYZ&extra=12345678901234567890",
            "v6" to "A".repeat(106)
        )
        val outDir = File("build/qr_verify").apply { mkdirs() }
        for ((tag, txt) in samples) {
            val matrix = QrCode.encode(txt)
            assertTrue("QR size must be valid ISO size for $tag", matrix.size in listOf(21, 25, 29, 33, 37, 41))
            val bmp = QrCode.toBitmap(txt, modulePx = 6, quietZone = 4)
            assertEquals((matrix.size + 8) * 6, bmp.width)
            assertEquals(bmp.width, bmp.height)
            FileOutputStream(File(outDir, "$tag.png")).use { fos ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
            }
        }
    }

    @Test
    fun localSetupServerValidatesTokenAndReceivesCredentials() {
        val received = AtomicReference<TransferPayload>()
        val latch = CountDownLatch(1)
        val server = LocalSetupServer(defaultFrench = true) { payload ->
            received.set(payload)
            latch.countDown()
        }
        val port = server.start()
        try {
            assertTrue("Port must be at most 4 digits, got $port", port in 1..9999)
            assertEquals(6, server.token.length)
            assertTrue("Token must be 6 digits, got ${server.token}", server.token.all { it.isDigit() })
            assertEquals("http://127.0.0.1:$port", server.shortUrlFor("127.0.0.1"))
            assertEquals("http://127.0.0.1:$port/?t=${server.token}", server.urlFor("127.0.0.1"))
            assertEquals(7, server.formattedToken().length)

            // No token -> 200 PIN entry page (for manual PC entry)
            val noToken = open("http://127.0.0.1:$port/")
            assertEquals(200, noToken.responseCode)
            val pinHtml = noToken.inputStream.bufferedReader().readText()
            assertTrue(pinHtml.contains("name=\"t\""))
            assertTrue(pinHtml.contains("123456"))

            // Wrong token -> 403
            val badToken = open("http://127.0.0.1:$port/?t=000000")
            assertEquals(403, badToken.responseCode)

            // Valid token (with optional space formatting like "123 456") -> 200 HTML form
            val okGet = open("http://127.0.0.1:$port/?t=${URLEncoder.encode(server.formattedToken(), "UTF-8")}")
            assertEquals(200, okGet.responseCode)
            val html = okGet.inputStream.bufferedReader().readText()
            assertTrue(html.contains("Xtream Codes"))
            assertTrue(html.contains("M3U URL"))
            assertEquals("nosniff", okGet.getHeaderField("X-Content-Type-Options"))
            assertEquals("no-store", okGet.getHeaderField("Cache-Control"))

            // Invalid method -> 405
            val badMethod = open("http://127.0.0.1:$port/submit", method = "GET")
            assertEquals(405, badMethod.responseCode)

            // Valid POST -> delivers Xtream credentials accurately
            val enc = { s: String -> URLEncoder.encode(s, "UTF-8") }
            val body = "t=${enc(server.token)}&mode=xtream&name=${enc("Salon TV")}&server=${enc("http://my.iptv:8080")}&username=${enc("alice")}&password=${enc("p@ss&1=2")}"
            val post = open("http://127.0.0.1:$port/submit", method = "POST", body = body)
            assertEquals(200, post.responseCode)
            assertTrue(latch.await(3, TimeUnit.SECONDS))
            val payload = received.get() as? TransferPayload.Xtream
            assertNotNull(payload)
            assertEquals("Salon TV", payload!!.name)
            assertEquals("http://my.iptv:8080", payload.serverUrl)
            assertEquals("alice", payload.username)
            assertEquals("p@ss&1=2", payload.password)
        } finally {
            server.stop()
        }
    }

    @Test
    fun localSetupServerLocksOutAfterRepeatedWrongPins() {
        val server = LocalSetupServer(defaultFrench = false) {}
        val port = server.start()
        try {
            val wrong = if (server.token == "000000") "111111" else "000000"
            repeat(9) {
                assertEquals(403, open("http://127.0.0.1:$port/?t=$wrong").responseCode)
            }
            // 10th wrong attempt locks the server -> 429 even for valid PIN afterwards.
            assertEquals(429, open("http://127.0.0.1:$port/?t=$wrong").responseCode)
            assertEquals(429, open("http://127.0.0.1:$port/?t=${server.token}").responseCode)
        } finally {
            server.stop()
        }
    }

    @Test
    fun localSetupServerParsesM3uPayload() {
        val form = LocalSetupServer.parseFormEncoded("mode=m3u&name=My+List&m3u_url=http%3A%2F%2Fh%2Fa.m3u&epg_url=http%3A%2F%2Fh%2Fe.xml")
        val p = LocalSetupServer.parsePayload(form) as? TransferPayload.M3uUrl
        assertNotNull(p)
        assertEquals("My List", p!!.name)
        assertEquals("http://h/a.m3u", p.m3uUrl)
        assertEquals("http://h/e.xml", p.epgUrl)
    }

    @Test
    fun localSetupFormAllowsBareIpForStalkerAndXtream() {
        val received = AtomicReference<TransferPayload>()
        val latch = CountDownLatch(1)
        val server = LocalSetupServer(defaultFrench = true) { payload ->
            received.set(payload)
            latch.countDown()
        }
        val port = server.start()
        try {
            val html = open("http://127.0.0.1:$port/?t=${server.token}").inputStream.bufferedReader().readText()
            assertTrue("Stalker portal_url must not use type=url (blocks bare IPs)",
                html.contains("id=\"portal_url\" name=\"portal_url\" type=\"text\" inputmode=\"url\""))
            assertTrue("Xtream server must not use type=url (blocks bare IPs)",
                html.contains("id=\"server\" name=\"server\" type=\"text\" inputmode=\"url\""))

            val body = "t=${server.token}&mode=stalker&name=Test&portal_url=192.0.2.10&mac=00%3A1A%3A79%3A11%3A22%3A33"
            val post = open("http://127.0.0.1:$port/submit", method = "POST", body = body)
            assertEquals(200, post.responseCode)
            assertTrue(latch.await(3, TimeUnit.SECONDS))
            val payload = received.get() as? TransferPayload.Stalker
            assertNotNull(payload)
            assertEquals("192.0.2.10", payload!!.portalUrl)
            assertEquals("http://192.0.2.10", dev.openstream.tv.data.api.StalkerClient.normalizePortalUrl(payload.portalUrl))
        } finally {
            server.stop()
        }
    }

    private fun open(url: String, method: String = "GET", body: String? = null): HttpURLConnection {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 3000
            readTimeout = 3000
            instanceFollowRedirects = false
        }
        if (body != null) {
            conn.doOutput = true
            val bytes = body.toByteArray(StandardCharsets.UTF_8)
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { it.write(bytes) }
        }
        return conn
    }
}
