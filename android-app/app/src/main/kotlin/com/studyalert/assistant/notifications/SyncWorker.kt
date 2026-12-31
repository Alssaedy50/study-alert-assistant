package com.studyalert.assistant.notifications

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.studyalert.assistant.data.SettingsStore
import com.studyalert.assistant.network.BackendApiClient
import java.time.LocalDate
import java.util.concurrent.TimeUnit

class SyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val store = SettingsStore(applicationContext)
        val settings = store.loadSettings()
        if (settings.serverUrl.isBlank()) return Result.success()

        return runCatching {
            val api = BackendApiClient()
            val events = api.getEvents(settings.serverUrl)
            // Deduplicate notifications by stable channel+message ID so edits don't re-spam alerts
            val previousKeys = store.loadCachedEvents()
                .map { "${it.channelId}_${it.messageId}" }
                .toSet()
            store.saveCachedEvents(events)

            NotificationHelper.scheduleAllAlarms(applicationContext, events, settings)

            if (settings.notificationsEnabled) {
                val today = LocalDate.now().toString()
                events.forEach { event ->
                    if (event.isDone) return@forEach
                    val key = "${event.channelId}_${event.messageId}"
                    val isUpcoming = event.date == null || event.date >= today
                    if (key !in previousKeys && event.isUrgent && isUpcoming) {
                        val dayTag = NotificationHelper.dayCountdownLabel(event.date)
                        val daySuffix = if (dayTag.isNotBlank()) " ($dayTag)" else ""
                        val prefix = if (event.eventType == "exam") "📝 اختبار$daySuffix" else "🚨 عاجل$daySuffix"
                        NotificationHelper.showNotification(
                            context = applicationContext,
                            id = event.id + 50000,
                            title = "$prefix: ${event.title}",
                            body = "${event.course}${if (!event.startTime.isNullOrBlank()) " • ${event.startTime}" else ""}${if (!event.locationOrLink.isNullOrBlank()) " | ${event.locationOrLink}" else ""}\n${event.notes.ifBlank { event.rawText.take(110) }}",
                            channelId = NotificationHelper.CHANNEL_URGENT
                        )
                    }
                }
            }
            Result.success()
        }.getOrElse {
            Result.retry()
        }
    }

    companion object {
        private const val WORK_NAME = "study_alert_periodic_sync"

        fun schedulePeriodicSync(context: Context) {
            runCatching {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
                val request = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
                    .setConstraints(constraints)
                    .build()
                WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                    WORK_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    request
                )
            }
        }
    }
}
