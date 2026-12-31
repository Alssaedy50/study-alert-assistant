package com.studyalert.assistant.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

enum class AuthStep {
    NEED_KEYS,
    NEED_PHONE,
    NEED_CODE,
    NEED_2FA,
    AUTHORIZED
}

@Serializable
data class AppSettings(
    val serverUrl: String = "https://study-alert-web-v7thlibyqq-nw.a.run.app",
    val telegramApiId: String = "",
    val telegramApiHash: String = "",
    val geminiApiKey: String = "",
    val groqApiKey: String = "",
    val openRouterApiKey: String = "",
    val phone: String = "",
    val alertMinutesBefore: Int = 30,
    val notificationsEnabled: Boolean = true,
    val eveningExamReminder: Boolean = true,
    val morningDigestEnabled: Boolean = true
)

@Serializable
data class StudyEvent(
    val id: Int = 0,
    @SerialName("channel_id") val channelId: Long = 0L,
    @SerialName("channel_title") val channelTitle: String = "",
    @SerialName("message_id") val messageId: Long = 0L,
    @SerialName("event_type") val eventType: String = "announcement",
    val course: String = "عام",
    val title: String = "",
    val date: String? = null,
    @SerialName("start_time") val startTime: String? = null,
    @SerialName("end_time") val endTime: String? = null,
    @SerialName("location_or_link") val locationOrLink: String? = null,
    val notes: String = "",
    @SerialName("raw_text") val rawText: String = "",
    @SerialName("is_urgent") val isUrgent: Boolean = false,
    @SerialName("is_done") val isDone: Boolean = false,
    @SerialName("message_date") val messageDate: String? = null,
    val source: String = "telegram"
)

@Serializable
data class TelegramChannel(
    val id: Long,
    val title: String,
    val username: String? = null,
    @SerialName("is_private") val isPrivate: Boolean = true,
    @SerialName("is_monitored") val isMonitored: Boolean = false
)

@Serializable
data class EventsResponse(
    val events: List<StudyEvent> = emptyList()
)

@Serializable
data class SingleEventResponse(
    val status: String = "",
    val event: StudyEvent
)

@Serializable
data class CleanupResponse(
    val status: String = "",
    val removed: Int = 0
)

@Serializable
data class ChannelsResponse(
    val channels: List<TelegramChannel> = emptyList()
)

@Serializable
data class HealthResponse(
    val status: String = "ok",
    @SerialName("has_keys") val hasKeys: Boolean = false,
    @SerialName("has_gemini") val hasGemini: Boolean = false,
    @SerialName("has_mtproto") val hasMtproto: Boolean = false,
    @SerialName("telegram_authorized") val telegramAuthorized: Boolean = false,
    @SerialName("monitored_count") val monitoredCount: Int = 0,
    @SerialName("ai_model") val aiModel: String = ""
)

@Serializable
data class AuthResponse(
    val status: String = "",
    val phone: String? = null
)

@Serializable
data class SyncResponse(
    val processed: Int = 0,
    val extracted: Int = 0,
    @SerialName("skipped_noise_media") val skippedNoiseMedia: Int = 0,
    val errors: Int = 0,
    @SerialName("last_error") val lastError: String? = null
)
