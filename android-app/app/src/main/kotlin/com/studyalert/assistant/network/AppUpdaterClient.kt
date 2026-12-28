package com.studyalert.assistant.network

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

@Serializable
data class AppReleaseInfo(
    val tagName: String,
    val title: String,
    val notes: String,
    val publishedDate: String,
    val downloadUrl: String,
    val htmlUrl: String,
    val sizeBytes: Long,
    val isNewer: Boolean
)

class AppUpdaterClient {
    private val apiClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    private val downloadClient = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }

    companion object {
        private const val RELEASES_API =
            "https://api.github.com/repos/Alssaedy50/study-alert-assistant/releases?per_page=8"

        fun getInstalledVersion(context: Context): String {
            return runCatching {
                val pInfo = context.packageManager.getPackageInfo(context.packageName, 0)
                pInfo.versionName ?: "1.0.3"
            }.getOrDefault("1.0.3")
        }

        fun compareVersions(remote: String, local: String): Int {
            val rParts = remote.trim().removePrefix("v").removePrefix("V")
                .split(".").map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
            val lParts = local.trim().removePrefix("v").removePrefix("V")
                .split(".").map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
            val maxLen = maxOf(rParts.size, lParts.size)
            for (i in 0 until maxLen) {
                val rv = rParts.getOrElse(i) { 0 }
                val lv = lParts.getOrElse(i) { 0 }
                if (rv != lv) return rv.compareTo(lv)
            }
            return 0
        }

        fun canInstallPackages(context: Context): Boolean {
            return Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
                context.packageManager.canRequestPackageInstalls()
        }

        fun openInstallPermissionSettings(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                runCatching {
                    val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                        data = Uri.parse("package:${context.packageName}")
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    }
                    context.startActivity(intent)
                }
            }
        }

        fun launchInstaller(context: Context, apkFile: File): Boolean {
            return runCatching {
                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    apkFile
                )
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK
                }
                context.startActivity(intent)
                true
            }.getOrDefault(false)
        }
    }

    suspend fun fetchReleases(currentVersion: String): List<AppReleaseInfo> = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(RELEASES_API)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "StudyAlert-Android/$currentVersion")
            .get()
            .build()

        apiClient.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                error("تعذر الاتصال بـ GitHub Releases (${response.code})")
            }
            val arr = json.parseToJsonElement(raw).jsonArray
            arr.mapNotNull { elem ->
                val obj = elem.jsonObject
                val isDraft = obj["draft"]?.jsonPrimitive?.booleanOrNull ?: false
                if (isDraft) return@mapNotNull null

                val tag = obj["tag_name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (tag.isBlank()) return@mapNotNull null
                val title = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { tag }
                val notes = obj["body"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val published = obj["published_at"]?.jsonPrimitive?.contentOrNull.orEmpty().take(10)
                val htmlUrl = obj["html_url"]?.jsonPrimitive?.contentOrNull.orEmpty()

                val assets = obj["assets"]?.jsonArray
                val apkAsset = assets
                    ?.map { it.jsonObject }
                    ?.firstOrNull { asset ->
                        val name = asset["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        name.endsWith(".apk", ignoreCase = true)
                    }
                val apkUrl = apkAsset?.get("browser_download_url")?.jsonPrimitive?.contentOrNull.orEmpty()
                val apkSize = apkAsset?.get("size")?.jsonPrimitive?.longOrNull ?: 0L
                if (apkUrl.isBlank()) return@mapNotNull null

                AppReleaseInfo(
                    tagName = tag,
                    title = title,
                    notes = notes,
                    publishedDate = published,
                    downloadUrl = apkUrl,
                    htmlUrl = htmlUrl,
                    sizeBytes = apkSize,
                    isNewer = compareVersions(tag, currentVersion) > 0
                )
            }
        }
    }

    suspend fun downloadApk(
        url: String,
        destFile: File,
        onProgress: (Int) -> Unit
    ): File = withContext(Dispatchers.IO) {
        destFile.parentFile?.mkdirs()
        if (destFile.exists()) destFile.delete()

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "StudyAlert-Android")
            .get()
            .build()

        downloadClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                error("فشل تحميل التحديث (${response.code})")
            }
            val body = response.body ?: error("ملف التحديث فارغ")
            val total = body.contentLength()
            var downloaded = 0L
            var lastReported = -1

            body.byteStream().use { input ->
                FileOutputStream(destFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        if (total > 0) {
                            val pct = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                            if (pct >= lastReported + 2 || pct == 100) {
                                lastReported = pct
                                onProgress(pct)
                            }
                        }
                    }
                    output.flush()
                }
            }
        }
        onProgress(100)
        destFile
    }
}
