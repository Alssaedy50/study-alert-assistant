package com.studyalert.assistant.network

import android.util.Base64
import com.studyalert.assistant.data.StudyEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

@Serializable
private data class GeminiExtractedItem(
    val event_type: String = "announcement",
    val course: String = "عام",
    val title: String = "",
    val date: String? = null,
    val start_time: String? = null,
    val end_time: String? = null,
    val location_or_link: String? = null,
    val notes: String = "",
    val is_urgent: Boolean = false
)

@Serializable
private data class GeminiExtractedBundle(
    val is_study_related: Boolean = false,
    val items: List<GeminiExtractedItem> = emptyList()
)

class GeminiDirectClient {
    private val client = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }

    suspend fun analyzeMessage(
        apiKey: String,
        channelTitle: String,
        messageText: String
    ): StudyEvent? = analyzeMultimodal(apiKey, channelTitle, messageText, null, null).firstOrNull()

    suspend fun analyzeMultimodal(
        apiKey: String,
        channelTitle: String,
        messageText: String = "",
        fileBytes: ByteArray? = null,
        mimeType: String? = null
    ): List<StudyEvent> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank() || (messageText.isBlank() && fileBytes == null)) return@withContext emptyList()

        val now = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
        val today = LocalDate.now()
        val in5Days = today.plusDays(5).toString()
        val prompt = """
            أنت مساعد أكاديمي فائق الدقة. حلل المحتوى التالي من القناة '$channelTitle' (نص أو صورة جدول أو ملف PDF).
            الوقت المرجعي الحالي: $now | نطاق الأولوية العاجلة (3-5 أيام): من $today إلى $in5Days
            أعد JSON فقط بدون أي نص إضافي وفق الهيكل التالي:
            {
              "is_study_related": boolean,
              "items": [
                {
                  "event_type": "lecture" | "exam" | "assignment" | "cancellation" | "announcement",
                  "course": "اسم المادة",
                  "title": "عنوان مختصر واضح بالعربية",
                  "date": "YYYY-MM-DD أو null",
                  "start_time": "HH:MM أو null",
                  "end_time": "HH:MM أو null",
                  "location_or_link": "القاعة أو الرابط أو null",
                  "notes": "ملخص التعليمات",
                  "is_urgent": boolean
                }
              ]
            }
            اقرأ كل صف وعمود في الجداول المرفقة وأدرج كل موعد كعنصر مستقل في items، واجعل is_urgent = true فقط للمواعيد بين $today و $in5Days أو التغييرات العاجلة.

            النص المرفق:
            $messageText
        """.trimIndent()

        val partsArray = buildJsonArray {
            add(buildJsonObject { put("text", prompt) })
            if (fileBytes != null && !mimeType.isNullOrBlank()) {
                val b64 = Base64.encodeToString(fileBytes, Base64.NO_WRAP)
                add(buildJsonObject {
                    put("inlineData", buildJsonObject {
                        put("mimeType", mimeType)
                        put("data", b64)
                    })
                })
            }
        }

        val bodyJson = buildJsonObject {
            put("contents", buildJsonArray {
                add(buildJsonObject {
                    put("parts", partsArray)
                })
            })
            put("generationConfig", buildJsonObject {
                put("responseMimeType", "application/json")
                put("temperature", 0.1)
            })
        }

        val models = if (fileBytes != null) {
            listOf("gemini-4-neon", "gemini-4-carbon", "gemini-helium", "gemini-4-hydrogen", "gemini-3.5-flash-lite")
        } else {
            listOf("gemini-helium", "gemini-4-neon", "gemini-4-hydrogen", "gemini-3.5-flash-lite")
        }

        var lastError = "تعذر الاتصال بـ Gemini"
        for (model in models) {
            val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=${apiKey.trim()}"
            val request = Request.Builder()
                .url(url)
                .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
                .build()

            val result = runCatching {
                client.newCall(request).execute().use { response ->
                    val rawBody = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        error("HTTP ${response.code}: $rawBody")
                    }
                    val root = json.parseToJsonElement(rawBody).jsonObject
                    val candidateText = root["candidates"]
                        ?.jsonArray?.firstOrNull()
                        ?.jsonObject?.get("content")
                        ?.jsonObject?.get("parts")
                        ?.jsonArray?.firstOrNull()
                        ?.jsonObject?.get("text")
                        ?.jsonPrimitive?.content
                        ?: return@use emptyList<StudyEvent>()

                    val bundle = json.decodeFromString<GeminiExtractedBundle>(candidateText)
                    if (!bundle.is_study_related || bundle.items.isEmpty()) return@use emptyList<StudyEvent>()

                    val baseId = (System.currentTimeMillis() % 1000000).toInt()
                    bundle.items.mapIndexed { idx, item ->
                        StudyEvent(
                            id = baseId * 10 + idx,
                            channelId = 0L,
                            channelTitle = channelTitle.ifBlank { "تحليل مباشر" },
                            messageId = System.currentTimeMillis() + idx,
                            eventType = item.event_type,
                            course = item.course.ifBlank { "عام" },
                            title = item.title.ifBlank { "إشعار دراسي" },
                            date = item.date,
                            startTime = item.start_time,
                            endTime = item.end_time,
                            locationOrLink = item.location_or_link,
                            notes = item.notes,
                            rawText = messageText,
                            isUrgent = item.is_urgent
                        )
                    }
                }
            }
            if (result.isSuccess) return@withContext result.getOrThrow()
            lastError = result.exceptionOrNull()?.message ?: lastError
        }

        throw IllegalStateException("خطأ من Gemini API: $lastError")
    }
}
