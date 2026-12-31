package com.studyalert.assistant.network

import android.util.Base64
import com.studyalert.assistant.data.AuthResponse
import com.studyalert.assistant.data.ChannelsResponse
import com.studyalert.assistant.data.CleanupResponse
import com.studyalert.assistant.data.EventsResponse
import com.studyalert.assistant.data.HealthResponse
import com.studyalert.assistant.data.SingleEventResponse
import com.studyalert.assistant.data.StudyEvent
import com.studyalert.assistant.data.SyncResponse
import com.studyalert.assistant.data.TelegramChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

class BackendApiClient {
    private val client = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }
    private val mediaType = "application/json".toMediaType()

    private fun normalizeBaseUrl(url: String): String = url.trim().trimEnd('/')

    suspend fun health(serverUrl: String): HealthResponse = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${normalizeBaseUrl(serverUrl)}/api/health")
            .get()
            .build()
        executeJson(req)
    }

    suspend fun saveConfig(
        serverUrl: String,
        apiId: Int,
        apiHash: String,
        geminiKey: String,
        groqKey: String = "",
        openRouterKey: String = ""
    ) = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("telegram_api_id", apiId)
            put("telegram_api_hash", apiHash)
            put("gemini_api_key", geminiKey)
            put("groq_api_key", groqKey)
            put("openrouter_api_key", openRouterKey)
        }.toString().toRequestBody(mediaType)

        val req = Request.Builder()
            .url("${normalizeBaseUrl(serverUrl)}/api/config")
            .post(body)
            .build()
        executeRaw(req)
    }

    suspend fun sendCode(serverUrl: String, phone: String): AuthResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("phone", phone)
        }.toString().toRequestBody(mediaType)

        val req = Request.Builder()
            .url("${normalizeBaseUrl(serverUrl)}/api/auth/send-code")
            .post(body)
            .build()
        executeJson(req)
    }

    suspend fun verifyCode(
        serverUrl: String,
        phone: String,
        code: String,
        password: String?
    ): AuthResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("phone", phone)
            put("code", code)
            if (!password.isNullOrBlank()) put("password", password)
        }.toString().toRequestBody(mediaType)

        val req = Request.Builder()
            .url("${normalizeBaseUrl(serverUrl)}/api/auth/verify")
            .post(body)
            .build()
        executeJson(req)
    }

    suspend fun getChannels(serverUrl: String): List<TelegramChannel> = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${normalizeBaseUrl(serverUrl)}/api/channels")
            .get()
            .build()
        executeJson<ChannelsResponse>(req).channels
    }

    suspend fun selectChannels(serverUrl: String, channelIds: List<Long>) = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("channel_ids", buildJsonArray {
                channelIds.forEach { add(JsonPrimitive(it)) }
            })
        }.toString().toRequestBody(mediaType)

        val req = Request.Builder()
            .url("${normalizeBaseUrl(serverUrl)}/api/channels/select")
            .post(body)
            .build()
        executeRaw(req)
    }

    suspend fun syncMessages(
        serverUrl: String,
        limit: Int = 20,
        force: Boolean = false
    ): SyncResponse = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${normalizeBaseUrl(serverUrl)}/api/sync?limit=$limit&force=$force")
            .post("{}".toRequestBody(mediaType))
            .build()
        executeJson(req)
    }

    suspend fun getEvents(serverUrl: String): List<StudyEvent> = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${normalizeBaseUrl(serverUrl)}/api/events")
            .get()
            .build()
        executeJson<EventsResponse>(req).events
    }

    suspend fun createEvent(serverUrl: String, event: StudyEvent): StudyEvent = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("event_type", event.eventType)
            put("course", event.course.ifBlank { "عام" })
            put("title", event.title)
            if (!event.date.isNullOrBlank()) put("date", event.date)
            if (!event.startTime.isNullOrBlank()) put("start_time", event.startTime)
            if (!event.endTime.isNullOrBlank()) put("end_time", event.endTime)
            if (!event.locationOrLink.isNullOrBlank()) put("location_or_link", event.locationOrLink)
            put("notes", event.notes)
            put("is_urgent", event.isUrgent)
            put("channel_title", event.channelTitle.ifBlank { "إضافة يدوية" })
        }.toString().toRequestBody(mediaType)

        val req = Request.Builder()
            .url("${normalizeBaseUrl(serverUrl)}/api/events")
            .post(body)
            .build()
        executeJson<SingleEventResponse>(req).event
    }

    suspend fun updateEvent(serverUrl: String, event: StudyEvent): StudyEvent = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("event_type", event.eventType)
            put("course", event.course.ifBlank { "عام" })
            put("title", event.title)
            put("date", event.date.orEmpty())
            put("start_time", event.startTime.orEmpty())
            put("end_time", event.endTime.orEmpty())
            put("location_or_link", event.locationOrLink.orEmpty())
            put("notes", event.notes)
            put("is_urgent", event.isUrgent)
            put("is_done", event.isDone)
        }.toString().toRequestBody(mediaType)

        val req = Request.Builder()
            .url("${normalizeBaseUrl(serverUrl)}/api/events/${event.id}")
            .put(body)
            .build()
        executeJson<SingleEventResponse>(req).event
    }

    suspend fun toggleEventDone(serverUrl: String, eventId: Int, isDone: Boolean): StudyEvent =
        withContext(Dispatchers.IO) {
            val body = buildJsonObject {
                put("is_done", isDone)
            }.toString().toRequestBody(mediaType)

            val req = Request.Builder()
                .url("${normalizeBaseUrl(serverUrl)}/api/events/$eventId/done")
                .patch(body)
                .build()
            executeJson<SingleEventResponse>(req).event
        }

    suspend fun cleanupNoise(serverUrl: String): Int = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${normalizeBaseUrl(serverUrl)}/api/events/cleanup-noise")
            .post("{}".toRequestBody(mediaType))
            .build()
        executeJson<CleanupResponse>(req).removed
    }

    suspend fun deleteEvent(serverUrl: String, eventId: Int) = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${normalizeBaseUrl(serverUrl)}/api/events/$eventId")
            .delete()
            .build()
        executeRaw(req)
    }

    suspend fun analyzeFile(
        serverUrl: String,
        channelTitle: String,
        text: String,
        fileBytes: ByteArray?,
        mimeType: String?
    ) = withContext(Dispatchers.IO) {
        val b64 = fileBytes?.let { Base64.encodeToString(it, Base64.NO_WRAP) }
        val body = buildJsonObject {
            put("channel_title", channelTitle)
            put("text", text)
            if (b64 != null) put("file_base64", b64)
            if (!mimeType.isNullOrBlank()) put("mime_type", mimeType)
        }.toString().toRequestBody(mediaType)

        val req = Request.Builder()
            .url("${normalizeBaseUrl(serverUrl)}/api/analyze-file")
            .post(body)
            .build()
        executeRaw(req)
    }

    private fun executeRaw(request: Request): String {
        client.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("خطأ الخادم (${resp.code}): $body")
            }
            return body
        }
    }

    private inline fun <reified T> executeJson(request: Request): T {
        val body = executeRaw(request)
        return json.decodeFromString<T>(body)
    }
}
