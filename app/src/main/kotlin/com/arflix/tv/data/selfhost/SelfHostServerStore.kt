package com.arflix.tv.data.selfhost

import android.content.Context
import androidx.datastore.preferences.core.stringPreferencesKey
import com.arflix.tv.util.authDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Where [SelfHostServer]'s URL is kept: auth_prefs, next to the session it belongs to, so
 * signing out (which clears auth_prefs) also returns the app to ARVIO Cloud.
 * AuthRepository writes it; this loads it at process start.
 */
internal object SelfHostServerStore {
    val URL_KEY = stringPreferencesKey("selfhost_server_url")

    private const val STARTUP_READ_TIMEOUT_MS = 1_500L

    /**
     * Blocking read, once, from Application.onCreate before anything builds an account URL from
     * Constants. auth_prefs is a few hundred bytes. If the read times out the app starts on
     * ARVIO Cloud URLs, and AuthRepository.checkAuthState sets the server from the same
     * preferences before it restores the session.
     */
    fun loadAtStartup(context: Context) {
        val stored = runBlocking(Dispatchers.IO) {
            withTimeoutOrNull(STARTUP_READ_TIMEOUT_MS) {
                runCatching { context.authDataStore.data.first()[URL_KEY] }.getOrNull()
            }
        }
        if (stored != null) SelfHostServer.set(stored)
    }
}
