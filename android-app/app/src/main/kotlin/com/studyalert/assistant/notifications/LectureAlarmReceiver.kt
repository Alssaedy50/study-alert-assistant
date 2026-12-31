package com.studyalert.assistant.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.studyalert.assistant.data.SettingsStore
import java.time.LocalDate

class LectureAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == NotificationHelper.ACTION_DAILY_DIGEST) {
            runCatching {
                val store = SettingsStore(context)
                val settings = store.loadSettings()
                if (!settings.notificationsEnabled || !settings.morningDigestEnabled) return
                val today = LocalDate.now().toString()
                val horizon = LocalDate.now().plusDays(5).toString()
                val events = store.loadCachedEvents().filterNot { it.isDone }
                val todayItems = events.filter { it.date == today }
                val urgentNear = events.filter { it.isUrgent && (it.date == null || (it.date >= today && it.date <= horizon)) }

                if (todayItems.isNotEmpty() || urgentNear.isNotEmpty()) {
                    val summary = buildString {
                        if (todayItems.isNotEmpty()) {
                            append("مواعيد اليوم (${todayItems.size}): ")
                            append(todayItems.take(3).joinToString(" • ") { it.title })
                        }
                        if (urgentNear.isNotEmpty()) {
                            if (isNotEmpty()) append("\n")
                            append("عاجل خلال 5 أيام (${urgentNear.size}): ")
                            append(urgentNear.take(3).joinToString(" • ") { "${it.title} (${it.date ?: "قريباً"})" })
                        }
                    }
                    NotificationHelper.showNotification(
                        context = context,
                        id = 90910,
                        title = "☀️ ملخصك الدراسي اليومي",
                        body = summary,
                        channelId = NotificationHelper.CHANNEL_DIGEST
                    )
                }
                NotificationHelper.scheduleDailyDigest(context)
            }
            return
        }

        val id = intent.getIntExtra("event_id", 1001)
        val title = intent.getStringExtra("title") ?: "موعد دراسي قريب"
        val body = intent.getStringExtra("body") ?: "تحقق من جدول محاضراتك اليوم"
        val channelId = intent.getStringExtra("channel_id") ?: NotificationHelper.CHANNEL_LECTURE
        NotificationHelper.showNotification(context, id, title, body, channelId)
    }
}
