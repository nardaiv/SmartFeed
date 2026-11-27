// Android push through Firebase Cloud Messaging (Phase 14). Active only when the build has a
// google-services.json; otherwise every call here is a no-op and alerts can go through ntfy.
//
// firebase-messaging 26 flow: FirebaseMessaging.register() → FcmService.onRegistered(token).
package dev.petfeeder.app.push

import android.annotation.SuppressLint
import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import dev.petfeeder.app.cloud.CloudClient
import dev.petfeeder.app.data.Prefs
import dev.petfeeder.app.notify.Notifications
import dev.petfeeder.app.transport.LanTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

object Fcm {
    fun available(context: Context) = FirebaseApp.getApps(context).isNotEmpty()

    /** Asks Firebase for a registration; the token arrives in [FcmService.onRegistered]. */
    fun requestRegistration(context: Context) {
        if (available(context)) FirebaseMessaging.getInstance().register()
    }

    /** Sends the saved token to the signed-in cloud account (the server ignores duplicates). */
    suspend fun syncWithCloud(context: Context): Boolean {
        val prefs = Prefs(context)
        val token = prefs.fcmToken() ?: return false
        val url = prefs.cloudUrl() ?: return false
        val session = prefs.cloudToken() ?: return false
        CloudClient(LanTransport.defaultClient, url, session).addPushTarget("fcm", token)
        return true
    }
}

// Lint's token-refresh check still expects the deprecated onNewToken; onRegistered replaces it in FCM 26.
@SuppressLint("MissingFirebaseInstanceTokenRefresh")
class FcmService : FirebaseMessagingService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** New or rotated token: keep it, and register it with the cloud account if signed in. */
    override fun onRegistered(token: String) {
        scope.launch {
            Prefs(applicationContext).setFcmToken(token)
            runCatching { Fcm.syncWithCloud(applicationContext) }
        }
    }

    /** Background messages are shown by the system; this handles the app being in the foreground. */
    override fun onMessageReceived(message: RemoteMessage) {
        val n = message.notification ?: return
        val channel = n.channelId ?: Notifications.ALERTS
        Notifications.show(applicationContext, (message.sentTime / 1000).toInt(), channel, n.body ?: return)
    }
}
