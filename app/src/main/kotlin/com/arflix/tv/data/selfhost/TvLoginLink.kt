package com.arflix.tv.data.selfhost

import kotlinx.coroutines.flow.MutableStateFlow
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString
import org.json.JSONException
import org.json.JSONObject
import java.net.URI
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Logging a TV in to a self-hosted server from a phone. The TV shows a QR code for its own page
 * (server/TvLoginServer): `http://<tv>:<port>/?t=<token>#k=<key>`. The page opens ARVIO on the
 * phone with [appLink]; after the user agrees, ARVIO posts a new session for the TV to
 * `/session`, encrypted with the key. The key is in the part of the address browsers never send,
 * so it reaches the phone only through the camera.
 */
data class TvLoginLink(val host: String, val port: Int, val token: String, val key: String) {

    val pageUrl: String get() = "http://$host:$port/?t=$token#k=$key"
    val sessionUrl: String get() = "http://$host:$port/session?t=$token"

    /** Shown on both screens, so that a link from anywhere else is noticed. */
    val matchCode: String get() = matchCodeFor(key)

    companion object {
        /** A link this phone was opened with, waiting for the user's answer. */
        val pending = MutableStateFlow<TvLoginLink?>(null)

        const val SCHEME = "arvio"
        const val HOST = "tv-login"
        private const val KEY_BYTES = 16
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
        private val TOKEN = Regex("^[A-Za-z0-9]{8,64}$")
        private val IPV4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
        private const val CODE_LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

        fun newKey(): String = ByteArray(KEY_BYTES).also(SecureRandom()::nextBytes).toByteString().base64Url().trimEnd('=')

        fun matchCodeFor(key: String): String {
            val digest = key.encodeUtf8().sha256()
            return (0 until 4).map { CODE_LETTERS[(digest[it].toInt() and 0xff) % CODE_LETTERS.length] }.joinToString("")
        }

        /**
         * `arvio://tv-login?host=…&port=…&t=…&k=…`. Any web page can open such a link, so only an
         * address inside the home network is accepted: a session must never go to the internet.
         */
        fun parse(link: String?): TvLoginLink? {
            val uri = link?.let { runCatching { URI(it) }.getOrNull() } ?: return null
            if (!uri.scheme.equals(SCHEME, ignoreCase = true) || uri.host != HOST) return null
            val query = uri.rawQuery.orEmpty().split('&').associate { it.substringBefore('=') to it.substringAfter('=', "") }
            val host = query["host"].orEmpty()
            val port = query["port"]?.toIntOrNull()?.takeIf { it in 1024..65535 } ?: return null
            val token = query["t"]?.takeIf { TOKEN.matches(it) } ?: return null
            val key = query["k"]?.takeIf { keyBytes(it) != null } ?: return null
            if (!IPV4.matches(host) || !SelfHostServer.canSendPasswordTo("http://$host")) return null
            return TvLoginLink(host, port, token, key)
        }

        private fun keyBytes(key: String): ByteArray? = key.decodeBase64()?.toByteArray()?.takeIf { it.size == KEY_BYTES }

        /** The session as it travels to the TV. */
        fun seal(key: String, baseUrl: String, accessToken: String, refreshToken: String): String {
            val plain = JSONObject().put("url", baseUrl).put("access_token", accessToken).put("refresh_token", refreshToken)
            val iv = ByteArray(IV_BYTES).also(SecureRandom()::nextBytes)
            val sealed = cipher(Cipher.ENCRYPT_MODE, requireNotNull(keyBytes(key)), iv).doFinal(plain.toString().toByteArray())
            return (iv + sealed).toByteString().base64()
        }

        /** What [seal] made with the same key, or null for anything else. */
        fun open(key: String, payload: String): TvLogin? {
            val data = payload.decodeBase64()?.toByteArray()?.takeIf { it.size > IV_BYTES } ?: return null
            return try {
                val plain = cipher(Cipher.DECRYPT_MODE, keyBytes(key) ?: return null, data.copyOf(IV_BYTES))
                    .doFinal(data, IV_BYTES, data.size - IV_BYTES)
                val json = JSONObject(String(plain))
                TvLogin(
                    baseUrl = SelfHostServer.normalize(json.getString("url")) ?: return null,
                    accessToken = json.getString("access_token").ifBlank { return null },
                    refreshToken = json.getString("refresh_token").ifBlank { return null },
                )
            } catch (_: GeneralSecurityException) {
                null
            } catch (_: JSONException) {
                null
            }
        }

        private fun cipher(mode: Int, key: ByteArray, iv: ByteArray): Cipher =
            Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv)) }
    }
}

/** A session on a self-hosted server, handed to this TV by a phone. */
data class TvLogin(val baseUrl: String, val accessToken: String, val refreshToken: String)
