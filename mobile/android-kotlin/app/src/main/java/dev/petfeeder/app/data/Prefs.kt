package dev.petfeeder.app.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first

private val Context.store by preferencesDataStore("petfeeder")

/** Small persisted settings: the last LAN feeder (for the background check) and its PIN session token. */
class Prefs(private val context: Context) {
    private object K {
        val lanUrl = stringPreferencesKey("lan_url")
        val token = stringPreferencesKey("token")
        val lastEventTs = longPreferencesKey("last_event_ts")
        val lowFoodNotified = booleanPreferencesKey("low_food_notified")
        val cloudUrl = stringPreferencesKey("cloud_url")
        val cloudToken = stringPreferencesKey("cloud_token")
        val ntfyTopic = stringPreferencesKey("ntfy_topic")
        val fcmToken = stringPreferencesKey("fcm_token")
    }

    suspend fun fcmToken(): String? = context.store.data.first()[K.fcmToken]
    suspend fun setFcmToken(t: String) = context.store.edit { it[K.fcmToken] = t }

    suspend fun cloudUrl(): String? = context.store.data.first()[K.cloudUrl]
    suspend fun cloudToken(): String? = context.store.data.first()[K.cloudToken]
    suspend fun ntfyTopic(): String? = context.store.data.first()[K.ntfyTopic]
    suspend fun setCloud(url: String, token: String?) = context.store.edit {
        it[K.cloudUrl] = url
        if (token == null) it.remove(K.cloudToken) else it[K.cloudToken] = token
    }
    suspend fun setNtfyTopic(t: String) = context.store.edit { it[K.ntfyTopic] = t }

    suspend fun lanUrl(): String? = context.store.data.first()[K.lanUrl]
    suspend fun token(): String? = context.store.data.first()[K.token]
    suspend fun lastEventTs(): Long = context.store.data.first()[K.lastEventTs] ?: 0
    suspend fun lowFoodNotified(): Boolean = context.store.data.first()[K.lowFoodNotified] ?: false

    suspend fun setLan(url: String?) = context.store.edit { if (url == null) it.remove(K.lanUrl) else it[K.lanUrl] = url }
    suspend fun setToken(t: String?) = context.store.edit { if (t == null) it.remove(K.token) else it[K.token] = t }
    suspend fun setLastEventTs(ts: Long) = context.store.edit { it[K.lastEventTs] = ts }
    suspend fun setLowFoodNotified(v: Boolean) = context.store.edit { it[K.lowFoodNotified] = v }
}
