package dev.petfeeder.app.notify

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.petfeeder.app.R
import dev.petfeeder.app.model.FeederEvent
import kotlinx.serialization.json.jsonPrimitive

object Notifications {
    const val ALERTS = "alerts"
    const val ACTIVITY = "activity"

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(ALERTS, "Feeder alerts", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Low food, jams, missed feeds, low battery"
        })
        nm.createNotificationChannel(NotificationChannel(ACTIVITY, "Feeding activity", NotificationManager.IMPORTANCE_LOW))
    }

    /** Same triggers as the server (backend notify.ForEvent): routine feed_done stays quiet. */
    fun forEvent(e: FeederEvent): Pair<String, String>? {
        fun s(k: String) = e.data[k]?.jsonPrimitive?.content
        return when (e.type) {
            "feed_fault" -> ALERTS to "Feeding failed: ${s("reason") ?: "unknown"}"
            "feed_missed" -> ALERTS to "A scheduled feed was missed"
            "feed_interrupted" -> ALERTS to "A feed was interrupted (power loss?)"
            "low_food" -> ALERTS to "Food is running low, refill the hopper"
            "battery_low" -> ALERTS to "Feeder battery is low"
            "ota_done" -> ACTIVITY to "Firmware updated to ${s("version") ?: "a new version"}"
            else -> null
        }
    }

    fun show(context: Context, id: Int, channel: String, text: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val n = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_feeder)
            .setContentTitle("Pet feeder")
            .setContentText(text)
            .setAutoCancel(true)
            .setPriority(if (channel == ALERTS) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_LOW)
            .build()
        NotificationManagerCompat.from(context).notify(id, n)
    }
}
