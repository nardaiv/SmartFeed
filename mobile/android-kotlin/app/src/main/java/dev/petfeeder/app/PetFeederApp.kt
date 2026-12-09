package dev.petfeeder.app

import android.app.Application
import dev.petfeeder.app.discovery.LocalNameDns
import dev.petfeeder.app.notify.Notifications
import dev.petfeeder.app.work.StatusWorker

class PetFeederApp : Application() {
    override fun onCreate() {
        super.onCreate()
        LocalNameDns.install(this)
        Notifications.createChannels(this)
        StatusWorker.schedule(this)
    }
}
