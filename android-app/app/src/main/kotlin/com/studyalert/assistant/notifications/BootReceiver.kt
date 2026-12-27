package com.studyalert.assistant.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.studyalert.assistant.data.SettingsStore

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == "android.intent.action.QUICKBOOT_POWERON") {
            runCatching {
                val store = SettingsStore(context)
                val settings = store.loadSettings()
                val events = store.loadCachedEvents()
                NotificationHelper.ensureChannel(context)
                NotificationHelper.scheduleAllAlarms(context, events, settings)
                SyncWorker.schedulePeriodicSync(context)
            }
        }
    }
}
