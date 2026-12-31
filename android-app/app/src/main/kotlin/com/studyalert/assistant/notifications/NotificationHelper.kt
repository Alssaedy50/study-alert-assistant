package com.studyalert.assistant.notifications

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.studyalert.assistant.MainActivity
import com.studyalert.assistant.data.AppSettings
import com.studyalert.assistant.data.StudyEvent
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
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
            vibrationPattern = longArrayOf(0, 300, 150, 300)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }

        val lectureChannel = NotificationChannel(
            CHANNEL_LECTURE,
            "تذكير المحاضرات والمهام",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "منبه قبل موعد المحاضرة أو التسليم"
            enableVibration(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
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

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        return runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.isIgnoringBatteryOptimizations(context.packageName)
        }.getOrDefault(false)
    }

    fun openBatteryOptimizationSettings(context: Context) {
        runCatching {
            val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
        }.onFailure {
            runCatching {
                val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:${context.packageName}")
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                context.startActivity(fallback)
            }
        }
    }

    fun parseDateSafe(raw: String?): LocalDate? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim().replace('/', '-')
        if (cleaned.equals("null", ignoreCase = true)) return null
        return runCatching { LocalDate.parse(cleaned) }.getOrElse {
            runCatching { LocalDate.parse(cleaned, DateTimeFormatter.ofPattern("yyyy-M-d")) }.getOrNull()
        }
    }

    fun parseTimeSafe(raw: String?): LocalTime? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim()
        if (cleaned.equals("null", ignoreCase = true)) return null
        return runCatching { LocalTime.parse(cleaned) }.getOrElse {
            runCatching { LocalTime.parse(cleaned, DateTimeFormatter.ofPattern("H:mm")) }.getOrNull()
        }
    }

    private fun isFreshMessage(messageDate: String?, hours: Long = 48): Boolean {
        if (messageDate.isNullOrBlank()) return false
        return runCatching {
            val normalized = messageDate.trim().replace(" ", "T")
            val odt = runCatching { OffsetDateTime.parse(normalized) }.getOrElse {
                LocalDateTime.parse(normalized.take(19)).atZone(ZoneId.systemDefault()).toOffsetDateTime()
            }
            val diffHours = ChronoUnit.HOURS.between(odt.toInstant(), java.time.Instant.now())
            diffHours <= hours
        }.getOrDefault(false)
    }

    fun dayCountdownLabel(dateStr: String?): String {
        val parsed = parseDateSafe(dateStr) ?: return ""
        val diff = ChronoUnit.DAYS.between(LocalDate.now(), parsed)
        return when {
            diff < 0L -> "منتهي"
            diff == 0L -> "اليوم"
            diff == 1L -> "غداً"
            diff == 2L -> "بعد يومين"
            diff in 3L..5L -> "بعد $diff أيام"
            else -> dateStr.orEmpty()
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

            val isUrgent = channelId == CHANNEL_URGENT
            val notification = NotificationCompat.Builder(context, channelId)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(
                    when (channelId) {
                        CHANNEL_URGENT -> NotificationCompat.PRIORITY_MAX
                        CHANNEL_DIGEST -> NotificationCompat.PRIORITY_DEFAULT
                        else -> NotificationCompat.PRIORITY_HIGH
                    }
                )
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .apply {
                    if (isUrgent) {
                        setDefaults(NotificationCompat.DEFAULT_ALL)
                        setCategory(NotificationCompat.CATEGORY_ALARM)
                    } else {
                        setCategory(NotificationCompat.CATEGORY_REMINDER)
                    }
                }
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
            title = "🚨 اختبار نظام التنبيهات الدقيق",
            body = "التنبيهات الاحترافية تعمل بدقة! ستصلك تذكيرات ليلة الاختبار، وصباح الاختبار، وقبل المحاضرة بالوقت المحدد.",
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
        val nowTime = LocalTime.now()
        val nowMillis = System.currentTimeMillis()

        events.forEach { event ->
            if (event.isDone) {
                cancelEventAlarms(context, event)
                return@forEach
            }

            val parsedDate = parseDateSafe(event.date)
            val parsedTime = parseTimeSafe(event.startTime)

            // Fallback: if date is missing but startTime exists AND event is urgent/fresh/manual,
            // schedule for today (if upcoming) or tomorrow so time-only exams never fail silently!
            val effectiveDate: LocalDate = parsedDate ?: run {
                val eligible = parsedTime != null && (
                    event.source == "manual" || event.isUrgent || isFreshMessage(event.messageDate, 48)
                )
                if (!eligible) return@forEach
                if (parsedTime.isAfter(nowTime)) today else today.plusDays(1)
            }

            if (effectiveDate.isBefore(today)) return@forEach

            val baseId = if (event.id > 0) abs(event.id) % 1000000 else abs(event.messageId.hashCode()) % 1000000
            val isUrgentChannel = event.isUrgent || event.eventType == "exam" || event.eventType == "cancellation"
            val channel = if (isUrgentChannel) CHANNEL_URGENT else CHANNEL_LECTURE
            val dayTag = if (parsedDate != null) dayCountdownLabel(event.date) else {
                if (effectiveDate == today) "اليوم" else "غداً"
            }

            // Stage 1: Pre-event countdown alarm (at startTime - minutesBefore, or 08:00 for urgent items without time)
            val stage1Time = parsedTime ?: if (isUrgentChannel) LocalTime.of(8, 0) else null
            if (stage1Time != null) {
                val triggerAt = LocalDateTime.of(effectiveDate, stage1Time)
                    .minusMinutes(if (parsedTime != null) settings.alertMinutesBefore.toLong() else 0L)
                val millis = triggerAt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                if (millis > nowMillis) {
                    val title = when {
                        event.eventType == "exam" -> "📝 اختبار ($dayTag): ${event.title}"
                        isUrgentChannel -> "🚨 عاجل ($dayTag): ${event.title}"
                        else -> "⏰ محاضرة بعد ${settings.alertMinutesBefore} د: ${event.title}"
                    }
                    val body = buildString {
                        append(event.course)
                        if (!event.startTime.isNullOrBlank()) append(" • الساعة ${event.startTime}")
                        if (!event.locationOrLink.isNullOrBlank()) append(" • ${event.locationOrLink}")
                        if (event.notes.isNotBlank()) append("\n${event.notes}")
                    }
                    if (scheduleExactOrIdle(context, baseId * 10 + 1, millis, title, body, channel)) {
                        scheduledCount++
                    }
                }
            }

            // Stage 2: Night-before reminder at 20:00 for upcoming exams and urgent tasks
            if (settings.eveningExamReminder && (event.eventType == "exam" || event.isUrgent)) {
                val nightBefore = LocalDateTime.of(effectiveDate.minusDays(1), LocalTime.of(20, 0))
                val millisNight = nightBefore.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                if (millisNight > nowMillis) {
                    val title = if (event.eventType == "exam") {
                        "🌙 تذكير ليلة الاختبار: ${event.title}"
                    } else {
                        "🌙 تذكير لغداً: ${event.title}"
                    }
                    val body = buildString {
                        append("${event.course} غداً ($effectiveDate)")
                        if (!event.startTime.isNullOrBlank()) append(" الساعة ${event.startTime}")
                        if (!event.locationOrLink.isNullOrBlank()) append(" | ${event.locationOrLink}")
                    }
                    if (scheduleExactOrIdle(context, baseId * 10 + 2, millisNight, title, body, CHANNEL_URGENT)) {
                        scheduledCount++
                    }
                }
            }

            // Stage 3: Same-day morning exam readiness alert at 06:45 AM (if exam starts at/after 08:30)
            if (event.eventType == "exam") {
                val examStart = parsedTime ?: LocalTime.of(9, 0)
                if (!examStart.isBefore(LocalTime.of(8, 30))) {
                    val morningPrep = LocalDateTime.of(effectiveDate, LocalTime.of(6, 45))
                    val millisMorning = morningPrep.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                    if (millisMorning > nowMillis) {
                        val title = "☀️ صباح الاختبار اليوم: ${event.title}"
                        val body = "${event.course} اليوم الساعة ${event.startTime ?: "المحددة"}${if (!event.locationOrLink.isNullOrBlank()) " — القاعة: ${event.locationOrLink}" else ""}"
                        if (scheduleExactOrIdle(context, baseId * 10 + 3, millisMorning, title, body, CHANNEL_URGENT)) {
                            scheduledCount++
                        }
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
            listOf(baseId * 10 + 1, baseId * 10 + 2, baseId * 10 + 3).forEach { req ->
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
