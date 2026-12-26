package com.arflix.tv.server

import com.arflix.tv.data.selfhost.TvLogin
import com.arflix.tv.data.selfhost.TvLoginLink
import fi.iki.elonen.NanoHTTPD
import org.json.JSONObject
import java.security.SecureRandom

/**
 * The page behind the TV's "log in with your phone" QR code (see [TvLoginLink]). Its button hands
 * over to ARVIO on the phone; a phone without ARVIO can type the server's address and password
 * instead. Like [PhoneInputServer] it answers only requests with the token from the QR code, and
 * runs only while the code is on screen.
 */
class TvLoginServer private constructor(
    port: Int,
    private val texts: Texts,
    private val onSession: (TvLogin) -> Unit,
    private val onPassword: (address: String, password: String) -> Unit,
) : NanoHTTPD(port) {

    /** The page's wording, in the app's language. */
    data class Texts(
        val title: String,
        val hint: String,
        val openApp: String,
        val orType: String,
        val address: String,
        val password: String,
        val send: String,
        val sent: String,
        val notSent: String,
        val expired: String,
    )

    val token: String = SecureRandom().let { random -> (1..16).map { TOKEN_LETTERS[random.nextInt(TOKEN_LETTERS.length)] }.joinToString("") }
    val key: String = TvLoginLink.newKey()

    fun link(host: String) = TvLoginLink(host, listeningPort, token, key)

    // One request per connection: the unread body of a refused one would garble the next.
    override fun serve(session: IHTTPSession): Response = respond(session).apply { closeConnection(true) }

    private fun respond(session: IHTTPSession): Response {
        if (session.parameters["t"]?.firstOrNull() != token) {
            return newFixedLengthResponse(Response.Status.FORBIDDEN, "text/plain; charset=utf-8", texts.expired)
        }
        return when {
            session.method == Method.GET && session.uri == "/" ->
                newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", page())
            session.method == Method.POST && session.uri == "/session" -> {
                val login = readJson(session)?.optString("payload")?.let { TvLoginLink.open(key, it) }
                if (login != null) onSession(login)
                answer(login != null)
            }
            session.method == Method.POST && session.uri == "/password" -> {
                val body = readJson(session)
                val address = body?.optString("address")?.trim().orEmpty()
                if (address.isNotEmpty()) onPassword(address, body!!.optString("password"))
                answer(address.isNotEmpty())
            }
            else -> newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Not found")
        }
    }

    private fun answer(ok: Boolean) = newFixedLengthResponse(
        if (ok) Response.Status.OK else Response.Status.BAD_REQUEST, "application/json", JSONObject().put("ok", ok).toString()
    )

    private fun readJson(session: IHTTPSession): JSONObject? {
        val length = session.headers["content-length"]?.toLongOrNull() ?: return null
        if (length > MAX_BODY_BYTES) return null
        val body = HashMap<String, String>()
        return runCatching {
            session.parseBody(body)
            JSONObject(body["postData"].orEmpty())
        }.getOrNull()
    }

    internal fun page(): String {
        val config = JSONObject()
            .put("token", token)
            .put("title", texts.title).put("hint", texts.hint).put("openApp", texts.openApp).put("orType", texts.orType)
            .put("address", texts.address).put("password", texts.password)
            .put("send", texts.send).put("sent", texts.sent).put("notSent", texts.notSent)
        // The config is embedded in a <script>: "</" must not close it early.
        return PAGE.replace("/*CONFIG*/null", config.toString().replace("</", "<\\/"))
    }

    companion object {
        private const val FIRST_PORT = 8115
        private const val MAX_BODY_BYTES = 32 * 1024L
        private const val TOKEN_LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"

        /** Starts on the first free port from 8115; null when none could be opened. Callbacks run off the main thread. */
        fun start(texts: Texts, onSession: (TvLogin) -> Unit, onPassword: (String, String) -> Unit): TvLoginServer? {
            for (port in FIRST_PORT until FIRST_PORT + 10) {
                val server = TvLoginServer(port, texts, onSession, onPassword)
                if (runCatching { server.start(SOCKET_READ_TIMEOUT, false) }.isSuccess) return server
            }
            return null
        }

        private val PAGE = """
<!DOCTYPE html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="referrer" content="no-referrer">
<title>ARVIO</title>
<style>
:root{color-scheme:dark}
body{margin:0;font-family:-apple-system,system-ui,sans-serif;background:#111;color:#eee}
main{max-width:520px;margin:0 auto;padding:24px 16px 40px}
h1{font-size:20px;margin:0 0 4px}
p{margin:0 0 20px;color:#999;font-size:14px}
label{display:block;font-size:14px;color:#bbb;margin:16px 0 6px}
input{width:100%;box-sizing:border-box;padding:12px;border-radius:10px;border:1px solid #333;background:#1c1c1c;color:#fff;font-size:16px}
a.go,button{display:block;box-sizing:border-box;width:100%;padding:14px;border:0;border-radius:10px;background:#e5397a;color:#fff;font-size:16px;font-weight:600;text-align:center;text-decoration:none}
button{margin-top:20px;background:#333}
#or{margin:28px 0 0}
#msg{margin-top:16px;font-size:15px;min-height:20px}
.ok{color:#5ad17a}.err{color:#ff6b6b}
[hidden]{display:none!important}
</style></head><body><main>
<h1 id="title"></h1><p id="hint"></p>
<a class="go" id="app" hidden></a><p id="or" hidden></p>
<form id="form"><label for="address" id="la"></label>
<input id="address" type="url" inputmode="url" autocapitalize="off" autocomplete="url" spellcheck="false">
<label for="password" id="lp"></label><input id="password" type="password" autocomplete="current-password">
<button type="submit" id="send"></button></form><div id="msg" role="status"></div>
</main><script>
const C=/*CONFIG*/null,E=id=>document.getElementById(id);
E('title').textContent=C.title;E('hint').textContent=C.hint;E('la').textContent=C.address;E('lp').textContent=C.password;E('send').textContent=C.send;
const key=(location.hash.match(/k=([A-Za-z0-9_-]+)/)||[])[1];
if(key&&/Android/i.test(navigator.userAgent)){
  const q='host='+location.hostname+'&port='+location.port+'&t='+C.token+'&k='+key;
  E('app').href='intent://tv-login?'+q+'#Intent;scheme=arvio;action=android.intent.action.VIEW;category=android.intent.category.BROWSABLE;end';
  E('app').textContent=C.openApp;E('app').hidden=false;E('or').textContent=C.orType;E('or').hidden=false;
}
E('form').onsubmit=async e=>{e.preventDefault();const m=E('msg');let ok=false;
  try{const r=await fetch('/password?t='+C.token,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({address:E('address').value,password:E('password').value})});ok=r.ok}catch(x){}
  m.textContent=ok?C.sent:C.notSent;m.className=ok?'ok':'err'};
</script></body></html>
"""
    }
}
