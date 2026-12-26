package com.arflix.tv.server

import com.arflix.tv.data.selfhost.TvLogin
import com.arflix.tv.data.selfhost.TvLoginLink
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.net.HttpURLConnection
import java.net.URL

/** org.json is part of the Android framework, so this runs under Robolectric. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class, manifest = Config.NONE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class TvLoginServerTest {
    private var login: TvLogin? = null
    private var typed: Pair<String, String>? = null
    private val server = TvLoginServer.start(
        TvLoginServer.Texts("</script><b>", "h", "o", "t", "a", "p", "s", "ok", "no", "expired"),
        onSession = { login = it }, onPassword = { address, password -> typed = address to password },
    )!!
    private val link = server.link("127.0.0.1")

    @After fun stop() = server.stop()

    private fun request(url: String, body: JSONObject? = null): Pair<Int, String> {
        val connection = URL(url).openConnection() as HttpURLConnection
        if (body != null) {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toString().toByteArray()) }
        }
        val code = connection.responseCode
        return code to (if (code < 400) connection.inputStream else connection.errorStream)?.bufferedReader()?.readText().orEmpty()
    }

    @Test fun aPhoneHandsOverASessionOnlyWithTheCodesKey() {
        val sealed = TvLoginLink.seal(link.key, "https://media.example/", "access", "refresh")
        assertFalse("nothing readable on the network", "refresh" in sealed)
        assertEquals(400, request(link.sessionUrl, JSONObject().put("payload", TvLoginLink.seal(TvLoginLink.newKey(), "https://evil.example", "a", "r"))).first)
        assertEquals(400, request(link.sessionUrl, JSONObject().put("payload", "junk")).first)
        assertEquals(403, request(link.sessionUrl + "x", JSONObject().put("payload", sealed)).first)
        assertNull(login)
        assertEquals(200, request(link.sessionUrl, JSONObject().put("payload", sealed)).first)
        assertEquals(TvLogin("https://media.example", "access", "refresh"), login)
    }

    @Test fun aPhoneWithoutArvioCanTypeTheDetails() {
        val url = link.sessionUrl.replace("/session", "/password")
        assertEquals(400, request(url, JSONObject().put("address", " ")).first)
        assertEquals(200, request(url, JSONObject().put("address", " https://media.example ").put("password", " p w ")).first)
        assertEquals("https://media.example" to " p w ", typed)
    }

    @Test fun thePageNeedsTheTokenAndNeverHoldsTheKey() {
        assertEquals(403, request("http://127.0.0.1:${link.port}/").first)
        val (code, page) = request(link.pageUrl)
        assertEquals(200, code)
        assertFalse(link.key in page)
        assertFalse("</script><b>" in page)
    }

    @Test fun onlyLinksToTheHomeNetworkAreAccepted() {
        fun parse(host: String, key: String = link.key, port: String = "8115") =
            TvLoginLink.parse("arvio://tv-login?host=$host&port=$port&t=${link.token}&k=$key")
        assertEquals(TvLoginLink("192.168.1.20", 8115, link.token, link.key), parse("192.168.1.20"))
        assertNotNull(parse("10.0.0.3"))
        for (host in listOf("8.8.8.8", "evil.example", "tv.local", "192.168.1.20.evil.example", "172.32.0.1", "999.1.1.1", "")) assertNull(host, parse(host))
        assertNull(parse("192.168.1.20", key = "short"))
        assertNull(parse("192.168.1.20", port = "80"))
        assertNull(TvLoginLink.parse("arvio://open?host=192.168.1.20&port=8115&t=${link.token}&k=${link.key}"))
        assertNull(TvLoginLink.parse(null))
        assertTrue(Regex("[A-Z2-9]{4}").matches(link.matchCode))
        assertNotEquals(TvLoginLink.newKey(), TvLoginLink.newKey())
    }
}
