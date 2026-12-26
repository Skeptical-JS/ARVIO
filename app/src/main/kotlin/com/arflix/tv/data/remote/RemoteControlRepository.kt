package com.arflix.tv.data.remote

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.arflix.tv.data.repository.AuthRepository
import com.arflix.tv.data.selfhost.SelfHostServer
import com.arflix.tv.util.settingsDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** An HTTP answer the remote routes use to say no: [code] and the body's `error`. */
internal class RemoteHttpException(val code: Int, val errorCode: String?) :
    Exception("HTTP $code${errorCode?.let { " ($it)" }.orEmpty()}")

/**
 * The controller side of remote control (web/docs/REMOTE-CONTROL.md): lists the browser tabs
 * connected to the self-hosted server, sends them commands, and watches their player status.
 * Only works while [SelfHostServer.isActive]; every call fails with
 * [RemoteError.NOT_CONFIGURED] otherwise.
 */
@Singleton
class RemoteControlRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val authRepository: AuthRepository,
) {
    /** The watch stream stays open for minutes between pings: no read timeout, no cache. */
    private val sseClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .cache(null)
            .build()
    }

    /** The receiver's stream: the server pings every 15 s, so silence means a dead connection. */
    private val receiverClient: OkHttpClient by lazy {
        sseClient.newBuilder().readTimeout(RECEIVER_SILENCE_MS, TimeUnit.MILLISECONDS).build()
    }

    private val idMutex = Mutex()
    @Volatile private var cachedPhoneId: String? = null

    /** This install's id as a controller, `[A-Za-z0-9_-]{8,64}`, kept across launches. */
    suspend fun phoneDeviceId(): String {
        cachedPhoneId?.let { return it }
        return idMutex.withLock {
            cachedPhoneId?.let { return@withLock it }
            val stored = context.settingsDataStore.data.first()[PHONE_DEVICE_ID_KEY]
                ?.takeIf { DEVICE_ID_PATTERN.matches(it) }
            val id = stored ?: UUID.randomUUID().toString().replace("-", "").also { fresh ->
                context.settingsDataStore.edit { it[PHONE_DEVICE_ID_KEY] = fresh }
            }
            cachedPhoneId = id
            id
        }
    }

    /** The name the browser shows for commands from this phone: the device name set in Android. */
    fun phoneName(): String {
        val userName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
            runCatching {
                Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
            }.getOrNull()
        } else null
        val name = userName?.trim()?.takeIf { it.isNotEmpty() }
            ?: listOf(Build.MANUFACTURER, Build.MODEL)
                .filter { !it.isNullOrBlank() }
                .let { parts ->
                    // "Google Pixel 8", not "Google Google Pixel 8".
                    if (parts.size == 2 && parts[1].startsWith(parts[0], ignoreCase = true)) parts[1]
                    else parts.joinToString(" ")
                }
        return name.filter { !it.isISOControl() }.trim().take(MAX_NAME_LENGTH).ifEmpty { "Android" }
    }

    /** The receiver used last, to preselect it in the picker. */
    val lastDeviceId: Flow<String?> = context.settingsDataStore.data
        .map { it[LAST_DEVICE_ID_KEY] }
        .distinctUntilChanged()

    suspend fun setLastDeviceId(deviceId: String) {
        context.settingsDataStore.edit { it[LAST_DEVICE_ID_KEY] = deviceId }
    }

    /** GET /api/remote/devices: online receivers, and those offline for under 10 minutes. */
    suspend fun listDevices(): RemoteResult<List<RemoteDeviceSummary>> {
        val url = endpoint("devices") ?: return RemoteResult.Failed(RemoteError.NOT_CONFIGURED)
        return authorized { token ->
            Request.Builder().url(url).get()
                .header("Authorization", "Bearer $token")
                .header("Cache-Control", "no-store")
                .build()
        }.then { body ->
            RemoteJson.parseDevices(RemoteJson.objectOrNull(body))
                ?.let { RemoteResult.Ok(it) }
                ?: RemoteResult.Failed(RemoteError.NETWORK, "Unexpected response")
        }
    }

    /**
     * POST /api/remote/command. Ok means the server handed the command to the tab; check
     * [RemoteCommandResult.ack] for whether the tab accepted it (null: it didn't answer in time).
     */
    suspend fun sendCommand(deviceId: String, command: RemoteCommand): RemoteResult<RemoteCommandResult> {
        val url = endpoint("command") ?: return RemoteResult.Failed(RemoteError.NOT_CONFIGURED)
        val payload = RemoteJson.commandRequest(deviceId, command, phoneDeviceId(), phoneName()).toString()
        return authorized { token ->
            Request.Builder().url(url)
                .post(payload.toRequestBody(JSON))
                .header("Authorization", "Bearer $token")
                .build()
        }.then { body ->
            RemoteJson.parseCommandResult(RemoteJson.objectOrNull(body))
                ?.let { RemoteResult.Ok(it) }
                ?: RemoteResult.Failed(RemoteError.NETWORK, "Unexpected response")
        }
    }

    /**
     * Live device list and player status: GET /api/remote/watch as server-sent events, for one
     * receiver ([deviceId]) or all of them. Reconnects with backoff while collected; after
     * [STREAM_FAILURES_BEFORE_POLLING] failed connections in a row it polls /devices every
     * [POLL_INTERVAL_MS] for a while, then tries the stream again.
     */
    fun watch(deviceId: String? = null): Flow<RemoteWatchEvent> = flow {
        var failures = 0
        var refreshedToken = false
        emit(RemoteWatchEvent.Connection(RemoteConnection.CONNECTING))
        while (true) {
            val base = SelfHostServer.remoteApiBase()
            if (base == null) {
                emit(RemoteWatchEvent.Connection(RemoteConnection.FAILED, RemoteError.NOT_CONFIGURED))
                delay(SLOW_RETRY_MS)
                continue
            }
            val token = authRepository.getAccessToken()
            if (token.isNullOrBlank()) {
                emit(RemoteWatchEvent.Connection(RemoteConnection.FAILED, RemoteError.UNAUTHORIZED))
                delay(SLOW_RETRY_MS)
                continue
            }
            val url = watchUrl(base, deviceId)
            if (url == null) {
                emit(RemoteWatchEvent.Connection(RemoteConnection.FAILED, RemoteError.NOT_CONFIGURED))
                delay(SLOW_RETRY_MS)
                continue
            }

            var received = false
            val failure: Exception? = try {
                sseEvents(url, token).collect { sse ->
                    val event = parseWatchEvent(sse) ?: return@collect
                    if (!received) {
                        received = true
                        failures = 0
                        refreshedToken = false
                        emit(RemoteWatchEvent.Connection(RemoteConnection.LIVE))
                    }
                    emit(event)
                }
                null
            } catch (e: RemoteHttpException) {
                e
            } catch (e: IOException) {
                e
            }
            if (failure is RemoteHttpException) {
                when {
                    failure.code == 401 && !refreshedToken -> {
                        refreshedToken = true
                        authRepository.refreshAccessToken()
                        continue
                    }
                    failure.code == 401 -> {
                        emit(RemoteWatchEvent.Connection(RemoteConnection.FAILED, RemoteError.UNAUTHORIZED))
                        delay(SLOW_RETRY_MS)
                        refreshedToken = false
                        continue
                    }
                    failure.code == 404 -> {
                        emit(RemoteWatchEvent.Connection(RemoteConnection.FAILED, RemoteError.NOT_FOUND))
                        delay(SLOW_RETRY_MS)
                        continue
                    }
                }
            }
            failure?.let { Log.w(TAG, "watch stream ended: ${it.message}") }
            failures++
            if (failures >= STREAM_FAILURES_BEFORE_POLLING) {
                var announced = false
                repeat(POLLS_BETWEEN_STREAM_ATTEMPTS) {
                    when (val result = listDevices()) {
                        is RemoteResult.Ok -> {
                            if (!announced) {
                                announced = true
                                emit(RemoteWatchEvent.Connection(RemoteConnection.POLLING))
                            }
                            emit(RemoteWatchEvent.Devices(result.value))
                        }
                        is RemoteResult.Failed -> {
                            announced = false
                            emit(RemoteWatchEvent.Connection(RemoteConnection.FAILED, result.error))
                        }
                    }
                    delay(POLL_INTERVAL_MS)
                }
            } else {
                emit(RemoteWatchEvent.Connection(RemoteConnection.CONNECTING))
                delay(RECONNECT_BASE_MS shl (failures - 1).coerceIn(0, 4))
            }
        }
    }

    // ---- receiver side (this device is a TV; see TvReceiver) ----

    /** One connection of GET /api/remote/events, which lists this TV. Fails as [sseEvents] does. */
    internal fun receiverEvents(tabId: String): Flow<SseEvent> = flow {
        val url = endpoint("events")?.newBuilder()
            ?.addQueryParameter("deviceId", phoneDeviceId())
            ?.addQueryParameter("tabId", tabId)
            ?.addQueryParameter("name", phoneName())
            ?.addQueryParameter("platform", TV_PLATFORM)
            ?.build() ?: throw IOException("No server")
        val token = authRepository.getAccessToken() ?: throw IOException("Not signed in")
        emitAll(sseEvents(url, token, receiverClient))
    }

    internal suspend fun postReceiverStatus(
        tabId: String, active: Boolean, profileId: String?, status: RemotePlayerStatus?,
    ): Boolean = postReceiver("status", JSONObject().apply {
        put("deviceId", phoneDeviceId())
        put("tabId", tabId)
        put("name", phoneName())
        put("platform", TV_PLATFORM)
        put("active", active)
        put("profileId", profileId ?: JSONObject.NULL)
        put("status", status?.let { RemoteJson.status(it) } ?: JSONObject.NULL)
    })

    internal suspend fun postReceiverAck(commandId: String, ack: RemoteCommandAck): Boolean =
        postReceiver("ack", JSONObject().put("commandId", commandId).put("ack", RemoteJson.ack(ack)))

    private suspend fun postReceiver(path: String, body: JSONObject): Boolean {
        val url = endpoint(path) ?: return false
        return authorized { token ->
            Request.Builder().url(url)
                .post(body.toString().toRequestBody(JSON))
                .header("Authorization", "Bearer $token")
                .build()
        } is RemoteResult.Ok
    }

    // ---- internals ----

    private fun endpoint(path: String): HttpUrl? =
        SelfHostServer.remoteApiBase()?.let { "$it/$path".toHttpUrlOrNull() }

    // The token goes in the Authorization header only (sseEvents): the access_token query
    // parameter is for EventSource, and a URL ends up in proxy logs and OkHttp's debug log.
    private fun watchUrl(base: String, deviceId: String?): HttpUrl? =
        "$base/watch".toHttpUrlOrNull()?.newBuilder()?.apply {
            deviceId?.let { addQueryParameter("deviceId", it) }
        }?.build()

    private fun parseWatchEvent(sse: SseEvent): RemoteWatchEvent? = when (sse.event) {
        "devices" -> RemoteJson.parseDevices(RemoteJson.objectOrNull(sse.data))?.let { RemoteWatchEvent.Devices(it) }
        "status" -> RemoteJson.objectOrNull(sse.data)?.let { json ->
            val id = json.optString("deviceId", "").takeIf { it.isNotEmpty() } ?: return@let null
            RemoteWatchEvent.Status(id, RemoteJson.parseStatus(json.optJSONObject("status")))
        }
        else -> null
    }

    /**
     * The events of one watch connection. Completes when the server closes the stream; fails
     * with [RemoteHttpException] for a non-2xx answer and IOException for a network error.
     * Cancelling the collector cancels the call, which unblocks the reading thread.
     */
    private fun sseEvents(url: HttpUrl, token: String, client: OkHttpClient = sseClient): Flow<SseEvent> = callbackFlow {
        val call = client.newCall(
            Request.Builder().url(url).get()
                .header("Authorization", "Bearer $token")
                .header("Accept", "text/event-stream")
                .header("Cache-Control", "no-store")
                .build()
        )
        val reader = launch(Dispatchers.IO) {
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) {
                        close(RemoteHttpException(response.code, errorCode(response)))
                        return@use
                    }
                    val source = response.body?.source()
                    if (source == null) {
                        close(IOException("Empty watch response"))
                        return@use
                    }
                    val parser = SseParser()
                    while (true) {
                        val line = source.readUtf8Line() ?: break
                        parser.feed(line)?.let { send(it) }
                    }
                    close()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                close(e)
            }
        }
        awaitClose {
            call.cancel()
            reader.cancel()
        }
    }

    /**
     * Runs one request with the household token; on 401 refreshes the token once and retries.
     * Returns the body of a 2xx answer.
     */
    private suspend fun authorized(build: (token: String) -> Request): RemoteResult<String> {
        if (!SelfHostServer.isActive) return RemoteResult.Failed(RemoteError.NOT_CONFIGURED)
        var token = authRepository.getAccessToken()
            ?.takeIf { it.isNotBlank() }
            ?: return RemoteResult.Failed(RemoteError.UNAUTHORIZED)
        repeat(2) { attempt ->
            val outcome = perform(build(token))
            if (outcome is HttpOutcome.Answer && outcome.code == 401 && attempt == 0) {
                token = authRepository.refreshAccessToken()?.takeIf { it.isNotBlank() }
                    ?: return RemoteResult.Failed(RemoteError.UNAUTHORIZED)
                return@repeat
            }
            return outcome.toResult()
        }
        return RemoteResult.Failed(RemoteError.UNAUTHORIZED)
    }

    private sealed interface HttpOutcome {
        data class Answer(val code: Int, val body: String?) : HttpOutcome
        data class NetworkFailure(val message: String?) : HttpOutcome
    }

    private suspend fun perform(request: Request): HttpOutcome = withContext(Dispatchers.IO) {
        try {
            okHttpClient.newCall(request).execute().use { response ->
                HttpOutcome.Answer(response.code, response.body?.string())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.w(TAG, "${request.method} ${request.url.encodedPath} failed: ${e.message}")
            HttpOutcome.NetworkFailure(e.message)
        }
    }

    private fun HttpOutcome.toResult(): RemoteResult<String> = when (this) {
        is HttpOutcome.NetworkFailure -> RemoteResult.Failed(RemoteError.NETWORK, message)
        is HttpOutcome.Answer -> {
            val error = RemoteJson.objectOrNull(body)?.optString("error", "")?.takeIf { it.isNotEmpty() }
            when {
                code in 200..299 -> RemoteResult.Ok(body.orEmpty())
                code == 401 -> RemoteResult.Failed(RemoteError.UNAUTHORIZED, error)
                code == 404 && error == "device_offline" -> RemoteResult.Failed(RemoteError.DEVICE_OFFLINE, error)
                // not_found, or a server too old to have the routes.
                code == 404 -> RemoteResult.Failed(RemoteError.NOT_FOUND, error)
                code == 400 || code == 413 -> RemoteResult.Failed(RemoteError.INVALID, error)
                else -> RemoteResult.Failed(RemoteError.NETWORK, error ?: "HTTP $code")
            }
        }
    }

    private inline fun <T> RemoteResult<String>.then(parse: (String) -> RemoteResult<T>): RemoteResult<T> =
        when (this) {
            is RemoteResult.Ok -> parse(value)
            is RemoteResult.Failed -> this
        }

    private fun errorCode(response: Response): String? = runCatching {
        // Error bodies are tiny JSON objects; don't read more than a few KiB of anything else.
        RemoteJson.objectOrNull(response.peekBody(4096).string())?.optString("error", "")?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    companion object {
        private const val TAG = "RemoteControl"
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private val PHONE_DEVICE_ID_KEY = stringPreferencesKey("remote_control_phone_device_id")
        private val LAST_DEVICE_ID_KEY = stringPreferencesKey("remote_control_last_device_id")
        private val DEVICE_ID_PATTERN = Regex("^[A-Za-z0-9_-]{8,64}$")
        private const val MAX_NAME_LENGTH = 60
        private const val RECEIVER_SILENCE_MS = 45_000L
        private const val RECONNECT_BASE_MS = 1_000L
        private const val SLOW_RETRY_MS = 30_000L
        const val POLL_INTERVAL_MS = 3_000L
        private const val STREAM_FAILURES_BEFORE_POLLING = 3
        /** About a minute of polling before the stream is tried again. */
        private const val POLLS_BETWEEN_STREAM_ATTEMPTS = 20

        /** Monotonic clock for [RemoteWatchState.reduce]. */
        fun nowMs(): Long = SystemClock.elapsedRealtime()
    }
}
