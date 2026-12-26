package com.arflix.tv.data.remote

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.arflix.tv.BuildConfig
import com.arflix.tv.R
import com.arflix.tv.data.selfhost.SelfHostServer
import com.arflix.tv.util.DeviceType
import com.arflix.tv.util.detectDeviceType
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Keeps [TvReceiver] connected while ARVIO is closed, so a phone can open it on this TV.
 * GitHub APK only (declared in the sideload manifest). Stops when the server is disconnected.
 */
@AndroidEntryPoint
class TvReceiverService : Service() {
    @Inject lateinit var receiver: TvReceiver

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        NotificationManagerCompat.from(this).createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_MIN)
                .setName(getString(R.string.tv_receiver_channel))
                .build()
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(getString(R.string.tv_receiver_notification))
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
        receiver.start()
        scope.launch {
            SelfHostServer.baseUrl.first { it == null }
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "TvReceiverService"
        private const val CHANNEL_ID = "tv_receiver"
        private const val NOTIFICATION_ID = 0x5EC1

        /** On a TV connected to a self-hosted server; does nothing anywhere else. */
        fun startIfNeeded(context: Context) {
            if (!BuildConfig.TV_RECEIVER_SERVICE || !SelfHostServer.isActive) return
            if (detectDeviceType(context) != DeviceType.TV) return
            try {
                ContextCompat.startForegroundService(context, Intent(context, TvReceiverService::class.java))
            } catch (e: Exception) {
                // The system refused a start from the background; the next app open starts it.
                Log.w(TAG, "not started: ${e.message}")
            }
        }
    }
}

/** Starts the receiver again after the TV restarts or ARVIO updates. */
class TvReceiverBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            TvReceiverService.startIfNeeded(context)
        }
    }
}
