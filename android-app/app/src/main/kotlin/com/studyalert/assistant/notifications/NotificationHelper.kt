package com.studyalert.assistant.notifications

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.studyalert.assistant.MainActivity
import com.studyalert.assistant.data.AppSettings
import com.studyalert.assistant.data.StudyEvent
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.abs

object NotificationHelper {
    const val CHANNEL_URGENT = "study_urgent_channel"
    const val CHANNEL_LECTURE = "study_lecture_channel"
    const val CHANNEL_DIGEST = "study_digest_channel"

    const val ACTION_EVENT_REMINDER = "com.studyalert.assistant.ACTION_EVENT_REMINDER"
    const val ACTION_DAILY_DIGEST = "com.studyalert.assistant.ACTION_DAILY_DIGEST"
    private const val DAILY_DIGEST_REQ_CODE = 90909

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val urgentChannel = NotificationChannel(
            CHANNEL_URGENT,
            "تنبيهات عاجلة واختبارات",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "إشعارات الاختبارات والتأجيلات والمهام القريبة خلال 3-5 أيام"
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 250, 150, 250)
        }

        val lectureChannel = NotificationChannel(
            CHANNEL_LECTURE,
            "تذكير المحاضرات والمهام",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "منبه قبل موعد المحاضرة أو التسليم"
            enableVibration(true)
        }

        val digestChannel = NotificationChannel(
            CHANNEL_DIGEST,
            "الملخص الصباحي اليومي",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "ملخص صباحي يومي بمهام ومحاضرات اليوم الساعة 7:00 صباحاً"
        }

        manager.createNotificationChannel(urgentChannel)
        manager.createNotificationChannel(lectureChannel)
        manager.createNotificationChannel(digestChannel)
    }

    fun hasNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun canScheduleExactAlarms(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            am.canScheduleExactAlarms()
        } else {
            true
        }
    }

    fun showNotification(
        context: Context,
        id: Int,
        title: String,
        body: String,
        channelId: String = CHANNEL_LECTURE
    ) {
        runCatching {
            ensureChannel(context)
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                id,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notification = NotificationCompat.Builder(context, channelId)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(
                    if (channelId == CHANNEL_DIGEST) NotificationCompat.PRIORITY_DEFAULT
                    else NotificationCompat.PRIORITY_HIGH
                )
                .setCategory(
                    if (channelId == CHANNEL_URGENT) NotificationCompat.CATEGORY_ALARM
                    else NotificationCompat.CATEGORY_REMINDER
                )
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .build()

            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.notify(id, notification)
        }
    }

    fun sendTestNotification(context: Context) {
        showNotification(
            context = context,
            id = 88888,
            title = "🚨 اختبار نظام التنبيهات الاحترافي",
            body = "التنبيهات تعمل بنجاح! ستصلك تذكيرات قبل المحاضرات والاختبارات وملخص صباحي يومي.",
            channelId = CHANNEL_URGENT
        )
    }

    fun scheduleAllAlarms(
        context: Context,
        events: List<StudyEvent>,
        settings: AppSettings
    ): Int {
        ensureChannel(context)
        if (!settings.notificationsEnabled) {
            cancelDailyDigest(context)
            events.forEach { cancelEventAlarms(context, it) }
            return 0
        }

        var scheduledCount = 0
        val today = LocalDate.now()

        events.forEach { event ->
            val dateStr = event.date ?: return@forEach
            val date = runCatching { LocalDate.parse(dateStr) }.getOrNull() ?: return@forEach
            if (date.isBefore(today)) return@forEach

            val baseId = if (event.id > 0) abs(event.id) % 1000000 else abs(event.messageId.hashCode()) % 1000000
            val isUrgentChannel = event.isUrgent || event.eventType == "exam" || event.eventType == "cancellation"
            val channel = if (isUrgentChannel) CHANNEL_URGENT else CHANNEL_LECTURE

            // Stage 1: Pre-event alarm (at startTime - minutesBefore, or 08:00 for urgent items without time)
            val parsedTime = event.startTime?.let { runCatching { LocalTime.parse(it) }.getOrNull() }
            val stage1Time = parsedTime ?: if (isUrgentChannel) LocalTime.of(8, 0) else null
            if (stage1Time != null) {
                val triggerAt = LocalDateTime.of(date, stage1Time)
                    .minusMinutes(if (parsedTime != null) settings.alertMinutesBefore.toLong() else 0L)
                val millis = triggerAt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                if (millis > System.currentTimeMillis()) {
                    val title = if (event.eventType == "exam") {
                        "📝 اختبار قريب: ${event.title}"
                    } else if (isUrgentChannel) {
                        "🚨 تنبيه عاجل: ${event.title}"
                    } else {
                        "⏰ تذكير محاضرة: ${event.title}"
                    }
                    val body = buildString {
                        append(event.course)
                        if (!event.startTime.isNullOrBlank()) append(" • الساعة ${event.startTime}")
                        if (!event.locationOrLink.isNullOrBlank()) append(" | ${event.locationOrLink}")
                    }
                    if (scheduleExactOrIdle(context, baseId * 10 + 1, millis, title, body, channel)) {
                        scheduledCount++
                    }
                }
            }

            // Stage 2: Night-before reminder at 20:00 for upcoming exams and urgent tasks
            if (settings.eveningExamReminder && (event.eventType == "exam" || event.isUrgent)) {
                val nightBefore = LocalDateTime.of(date.minusDays(1), LocalTime.of(20, 0))
                val millisNight = nightBefore.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                if (millisNight > System.currentTimeMillis()) {
                    val title = "🌙 استعد لغداً: ${event.title}"
                    val body = "${event.course} غداً (${event.date})${if (!event.startTime.isNullOrBlank()) " الساعة ${event.startTime}" else ""}"
                    if (scheduleExactOrIdle(context, baseId * 10 + 2, millisNight, title, body, CHANNEL_URGENT)) {
                        scheduledCount++
                    }
                }
            }
        }

        if (settings.morningDigestEnabled) {
            scheduleDailyDigest(context)
        } else {
            cancelDailyDigest(context)
        }

        return scheduledCount
    }

    fun scheduleDailyDigest(context: Context) {
        runCatching {
            val now = LocalDateTime.now()
            var target = LocalDateTime.of(now.toLocalDate(), LocalTime.of(7, 0))
            if (!target.isAfter(now)) {
                target = target.plusDays(1)
            }
            val millis = target.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            val intent = Intent(context, LectureAlarmReceiver::class.java).apply {
                action = ACTION_DAILY_DIGEST
            }
            val pi = PendingIntent.getBroadcast(
                context,
                DAILY_DIGEST_REQ_CODE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            setAlarmSafe(am, millis, pi)
        }
    }

    fun cancelDailyDigest(context: Context) {
        runCatching {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val intent = Intent(context, LectureAlarmReceiver::class.java).apply {
                action = ACTION_DAILY_DIGEST
            }
            val pi = PendingIntent.getBroadcast(
                context,
                DAILY_DIGEST_REQ_CODE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            am.cancel(pi)
        }
    }

    fun cancelEventAlarms(context: Context, event: StudyEvent) {
        runCatching {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val baseId = if (event.id > 0) abs(event.id) % 1000000 else abs(event.messageId.hashCode()) % 1000000
            listOf(baseId * 10 + 1, baseId * 10 + 2).forEach { req ->
                val pi = PendingIntent.getBroadcast(
                    context,
                    req,
                    Intent(context, LectureAlarmReceiver::class.java).setAction(ACTION_EVENT_REMINDER),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                am.cancel(pi)
            }
        }
    }

    private fun scheduleExactOrIdle(
        context: Context,
        requestCode: Int,
        triggerMillis: Long,
        title: String,
        body: String,
        channelId: String
    ): Boolean {
        return runCatching {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val intent = Intent(context, LectureAlarmReceiver::class.java).apply {
                action = ACTION_EVENT_REMINDER
                putExtra("event_id", requestCode)
                putExtra("title", title)
                putExtra("body", body)
                putExtra("channel_id", channelId)
            }
            val pi = PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            setAlarmSafe(am, triggerMillis, pi)
            true
        }.getOrDefault(false)
    }

    private fun setAlarmSafe(am: AlarmManager, triggerMillis: Long, pi: PendingIntent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMillis, pi)
        } else {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMillis, pi)
        }
    }
}
