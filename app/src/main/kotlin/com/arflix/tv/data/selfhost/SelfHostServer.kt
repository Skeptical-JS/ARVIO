package com.arflix.tv.data.selfhost

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The self-hosted ARVIO web server this install syncs with instead of ARVIO Cloud,
 * e.g. "http://media.tailnet.ts.net:3000". Null means ARVIO Cloud.
 *
 * When set, sign-in and account sync use [accountApiBase] (the server's
 * /api/account routes) and remote control uses [remoteApiBase]. Every other
 * cloud endpoint (TMDB proxy, TV sign-in, usage events) stays on ARVIO Cloud.
 *
 * The value is persisted by AuthRepository and loaded into memory at app start,
 * so the URL getters in Constants can read it without suspending.
 */
object SelfHostServer {
    private val _baseUrl = MutableStateFlow<String?>(null)
    val baseUrl: StateFlow<String?> = _baseUrl.asStateFlow()

    fun current(): String? = _baseUrl.value

    val isActive: Boolean get() = current() != null

    fun accountApiBase(): String? = current()?.let(::accountApiBaseFor)

    /** The account API of [baseUrl], a value [normalize] returned; used before the server is set. */
    fun accountApiBaseFor(baseUrl: String): String = "$baseUrl/api/account"

    fun remoteApiBase(): String? = current()?.let { "$it/api/remote" }

    /** Sets the in-memory value only. Persisting it is AuthRepository's job. */
    fun set(url: String?) {
        _baseUrl.value = normalize(url)
    }

    /**
     * Accepts "host:port", "http://host:port/", "https://host/some/path".
     * Adds http:// when no scheme is given, drops trailing slashes, and
     * rejects anything that is not http(s) with a host. A query or fragment is
     * rejected too: the API paths are appended to the result.
     */
    fun normalize(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val withScheme = if (trimmed.contains("://")) trimmed else "http://$trimmed"
        // Parsed before the trailing slashes go, so "http://" is not read as the host "http".
        val uri = runCatching { java.net.URI(withScheme) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        if (uri.host.isNullOrBlank()) return null
        if (uri.rawQuery != null || uri.rawFragment != null) return null
        return withScheme.trimEnd('/')
    }
}
