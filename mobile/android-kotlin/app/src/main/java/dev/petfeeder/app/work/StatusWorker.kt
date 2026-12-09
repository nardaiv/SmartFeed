// Local notifications without any server (plan.md Phase 11): every 15 min, if the phone can reach the
// feeder on the home LAN, read its status and new events and notify about problems.
package dev.petfeeder.app.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.petfeeder.app.data.Prefs
import dev.petfeeder.app.discovery.LocalNameDns
import dev.petfeeder.app.notify.Notifications
import dev.petfeeder.app.transport.LanTransport
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.TimeUnit

class StatusWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val prefs = Prefs(applicationContext)
        val url = prefs.lanUrl() ?: return Result.success()  // no LAN feeder remembered yet
        val lan = LanTransport(url, prefs.token())
        // Not on the home network (or the feeder is in ECO with Wi-Fi off): nothing to do, try next period.
        val status = runCatching { lan.status() }.getOrElse { return Result.success() }
        // Keep the fallback address of a `.local` feeder fresh.
        url.toHttpUrlOrNull()?.takeIf { LocalNameDns.isLocalName(it.host) }?.let { u ->
            runCatching { LocalNameDns.shared.remember(u, status.ip, lan.info().deviceId) }
        }
        val lowPct = runCatching { lan.getConfig().hopper.lowPct }.getOrDefault(15)

        // Low food: notify once, re-arm after a refill.
        val low = status.hopperPct in 0 until lowPct
        if (low && !prefs.lowFoodNotified()) {
            Notifications.show(applicationContext, 1, Notifications.ALERTS, "Food is low (${status.hopperPct} %)")
        }
        prefs.setLowFoodNotified(low)

        val since = prefs.lastEventTs()
        val fresh = runCatching { lan.events() }.getOrDefault(emptyList()).filter { it.ts > since }
        for (e in fresh) {
            if (e.type == "low_food") continue  // covered above
            Notifications.forEvent(e)?.let { (ch, text) -> Notifications.show(applicationContext, e.ts.toInt(), ch, text) }
        }
        fresh.maxOfOrNull { it.ts }?.let { prefs.setLastEventTs(it) }
        return Result.success()
    }

    companion object {
        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<StatusWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("status", ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}
