package dev.petfeeder.app.ota

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.content.pm.PackageManager
import android.os.Build
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.petfeeder.app.R
import dev.petfeeder.app.notify.Notifications
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * Foreground service while the phone streams firmware over BLE (plan.md Phase 12). The transfer itself
 * runs in the ViewModel; this keeps the process at foreground priority (so Android doesn't throttle or
 * kill it when the user switches apps) and shows progress in a notification.
 */
class OtaService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    // ServiceCompat drops the type below API 29, so the API-29 constant is safe here.
    @SuppressLint("InlinedApi")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ServiceCompat.startForeground(this, ID, build(0), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        scope.launch {
            progress.collect { pct ->
                if (pct == null) {
                    stopSelf()
                } else if (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(
                        this@OtaService, Manifest.permission.POST_NOTIFICATIONS,
                    ) == PackageManager.PERMISSION_GRANTED
                ) {
                    NotificationManagerCompat.from(this@OtaService).notify(ID, build(pct))
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun build(pct: Int): Notification = NotificationCompat.Builder(this, Notifications.ACTIVITY)
        .setSmallIcon(R.drawable.ic_feeder)
        .setContentTitle("Updating the feeder")
        .setContentText("Sending over Bluetooth: $pct %")
        .setProgress(100, pct, false)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .build()

    companion object {
        private const val ID = 4242
        /** Percent sent, or null when the transfer is over (stops the service). */
        val progress = MutableStateFlow<Int?>(null)

        fun start(context: Context) {
            progress.value = 0
            ContextCompat.startForegroundService(context, Intent(context, OtaService::class.java))
        }

        fun stop() { progress.value = null }
    }
}
