package com.studyalert.assistant.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.studyalert.assistant.data.AppSettings
import com.studyalert.assistant.data.AuthStep
import com.studyalert.assistant.data.SettingsStore
import com.studyalert.assistant.data.StudyEvent
import com.studyalert.assistant.data.TelegramChannel
import com.studyalert.assistant.network.AppReleaseInfo
import com.studyalert.assistant.network.AppUpdaterClient
import com.studyalert.assistant.network.BackendApiClient
import com.studyalert.assistant.network.GeminiDirectClient
import com.studyalert.assistant.notifications.NotificationHelper
import com.studyalert.assistant.notifications.SyncWorker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

data class StudyUiState(
    val settings: AppSettings = AppSettings(),
    val authStep: AuthStep = AuthStep.NEED_KEYS,
    val events: List<StudyEvent> = emptyList(),
    val channels: List<TelegramChannel> = emptyList(),
    val isLoading: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val pendingSharedText: String? = null,
    val monitoredCount: Int = 0,
    val installedVersion: String = "1.0.4",
    val releases: List<AppReleaseInfo> = emptyList(),
    val checkingUpdates: Boolean = false,
    val updateCheckError: String? = null,
    val downloadingTag: String? = null,
    val downloadProgress: Int = 0,
    val downloadedApkPath: String? = null,
    val downloadedTag: String? = null
)

class StudyViewModel(application: Application) : AndroidViewModel(application) {
    private val store = SettingsStore(application)
    private val backendApi = BackendApiClient()
    private val geminiDirect = GeminiDirectClient()
    private val updaterClient = AppUpdaterClient()

    private val _uiState = MutableStateFlow(
        StudyUiState(
            settings = store.loadSettings(),
            events = store.loadCachedEvents(),
            installedVersion = AppUpdaterClient.getInstalledVersion(application)
        )
    )
    val uiState: StateFlow<StudyUiState> = _uiState.asStateFlow()

    init {
        runCatching { NotificationHelper.ensureChannel(application) }
        runCatching { SyncWorker.schedulePeriodicSync(application) }
        refreshStatus()
    }

    fun clearMessages() {
        _uiState.update { it.copy(statusMessage = null, errorMessage = null) }
    }

    fun clearPendingSharedText() {
        _uiState.update { it.copy(pendingSharedText = null) }
    }

    fun handleSharedMessage(sharedText: String) {
        if (sharedText.isBlank()) return
        val s = _uiState.value.settings
        if (s.geminiApiKey.isNotBlank() || s.serverUrl.isNotBlank()) {
            analyzeMultimodalContent("مشاركة من تليجرام", sharedText, null, null)
        } else {
            _uiState.update { it.copy(pendingSharedText = sharedText) }
        }
    }

    fun saveAllKeys(
        serverUrl: String,
        apiId: String,
        apiHash: String,
        geminiKey: String,
        groqKey: String = "",
        openRouterKey: String = "",
        alertMinutes: Int
    ) {
        val updated = _uiState.value.settings.copy(
            serverUrl = serverUrl.trim().ifBlank { "https://study-alert-web-v7thlibyqq-nw.a.run.app" },
            telegramApiId = apiId.trim(),
            telegramApiHash = apiHash.trim(),
            geminiApiKey = geminiKey.trim(),
            groqApiKey = groqKey.trim(),
            openRouterApiKey = openRouterKey.trim(),
            alertMinutesBefore = alertMinutes.coerceIn(5, 180)
        )
        store.saveSettings(updated)
        _uiState.update { it.copy(settings = updated, isLoading = true, errorMessage = null) }

        viewModelScope.launch {
            runCatching {
                val parsedId = updated.telegramApiId.toIntOrNull()
                    ?: throw IllegalArgumentException("Telegram API ID يجب أن يكون رقماً صحيحاً")
                if (updated.telegramApiHash.isBlank()) {
                    throw IllegalArgumentException("يرجى تعبئة Telegram API Hash")
                }
                if (updated.geminiApiKey.isBlank() && updated.groqApiKey.isBlank() && updated.openRouterApiKey.isBlank()) {
                    throw IllegalArgumentException("يرجى تعبئة مفتاح ذكاء اصطناعي واحد على الأقل (Gemini أو Groq أو OpenRouter)")
                }
                backendApi.saveConfig(
                    serverUrl = updated.serverUrl,
                    apiId = parsedId,
                    apiHash = updated.telegramApiHash,
                    geminiKey = updated.geminiApiKey,
                    groqKey = updated.groqApiKey,
                    openRouterKey = updated.openRouterApiKey
                )
            }.onSuccess {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        statusMessage = "تم حفظ المفاتيح في السحابة بنجاح"
                    )
                }
                refreshStatus()
            }.onFailure { err ->
                _uiState.update {
                    it.copy(isLoading = false, errorMessage = err.message ?: "فشل حفظ المفاتيح")
                }
            }
        }
    }

    fun refreshStatus() {
        val s = _uiState.value.settings
        if (s.serverUrl.isBlank()) return

        viewModelScope.launch {
            runCatching {
                val health = backendApi.health(s.serverUrl)
                val step = when {
                    !health.hasKeys -> AuthStep.NEED_KEYS
                    health.telegramAuthorized -> AuthStep.AUTHORIZED
                    else -> AuthStep.NEED_PHONE
                }
                _uiState.update {
                    it.copy(
                        authStep = step,
                        monitoredCount = health.monitoredCount
                    )
                }
                if (health.telegramAuthorized) {
                    loadChannelsInternal(s.serverUrl)
                }
                loadEventsInternal(s.serverUrl)
            }.onFailure { err ->
                // Do not block startup UI if offline; show error gently only when keys exist
                if (s.geminiApiKey.isNotBlank()) {
                    _uiState.update {
                        it.copy(errorMessage = "تعذر تحديث البيانات: ${err.message}")
                    }
                }
            }
        }
    }

    fun sendLoginCode(phone: String) {
        val s = _uiState.value.settings.copy(phone = phone.trim())
        store.saveSettings(s)
        _uiState.update { it.copy(settings = s, isLoading = true, errorMessage = null) }

        viewModelScope.launch {
            runCatching {
                backendApi.sendCode(s.serverUrl, s.phone)
            }.onSuccess { res ->
                val nextStep = if (res.status == "already_authorized") {
                    AuthStep.AUTHORIZED
                } else {
                    AuthStep.NEED_CODE
                }
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        authStep = nextStep,
                        statusMessage = if (nextStep == AuthStep.AUTHORIZED) {
                            "الحساب متصل بالفعل"
                        } else {
                            "تم إرسال رمز التحقق إلى تليجرام"
                        }
                    )
                }
                if (nextStep == AuthStep.AUTHORIZED) {
                    loadChannels()
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isLoading = false, errorMessage = err.message) }
            }
        }
    }

    fun verifyLoginCode(code: String, password: String?) {
        val s = _uiState.value.settings
        _uiState.update { it.copy(isLoading = true, errorMessage = null) }

        viewModelScope.launch {
            runCatching {
                backendApi.verifyCode(s.serverUrl, s.phone, code.trim(), password)
            }.onSuccess { res ->
                when (res.status) {
                    "2fa_required" -> _uiState.update {
                        it.copy(
                            isLoading = false,
                            authStep = AuthStep.NEED_2FA,
                            statusMessage = "يرجى إدخال كلمة مرور التحقق بخطوتين (2FA)"
                        )
                    }
                    "authorized" -> {
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                authStep = AuthStep.AUTHORIZED,
                                statusMessage = "تم تسجيل الدخول وحفظ الجلسة في السحابة!"
                            )
                        }
                        loadChannels()
                    }
                    else -> _uiState.update { it.copy(isLoading = false) }
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isLoading = false, errorMessage = err.message) }
            }
        }
    }

    fun loadChannels() {
        val s = _uiState.value.settings
        _uiState.update { it.copy(isLoading = true, errorMessage = null) }
        viewModelScope.launch {
            runCatching {
                loadChannelsInternal(s.serverUrl)
            }.onSuccess {
                _uiState.update { it.copy(isLoading = false) }
            }.onFailure { err ->
                _uiState.update { it.copy(isLoading = false, errorMessage = err.message) }
            }
        }
    }

    private suspend fun loadChannelsInternal(serverUrl: String) {
        val channels = backendApi.getChannels(serverUrl)
        _uiState.update {
            it.copy(
                channels = channels,
                monitoredCount = channels.count { ch -> ch.isMonitored }
            )
        }
    }

    fun toggleChannelSelection(channelId: Long) {
        val updated = _uiState.value.channels.map {
            if (it.id == channelId) it.copy(isMonitored = !it.isMonitored) else it
        }
        _uiState.update { it.copy(channels = updated) }
    }

    fun saveSelectedChannels() {
        val s = _uiState.value.settings
        val selectedIds = _uiState.value.channels.filter { it.isMonitored }.map { it.id }
        _uiState.update { it.copy(isLoading = true, errorMessage = null) }
        viewModelScope.launch {
            runCatching {
                backendApi.selectChannels(s.serverUrl, selectedIds)
            }.onSuccess {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        monitoredCount = selectedIds.size,
                        statusMessage = "تم تفعيل مراقبة ${selectedIds.size} قناة (تلقائي 24/7)"
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isLoading = false, errorMessage = err.message) }
            }
        }
    }

    fun syncNow(force: Boolean = false, limit: Int = 20) {
        val s = _uiState.value.settings
        _uiState.update { it.copy(isLoading = true, errorMessage = null) }
        viewModelScope.launch {
            runCatching {
                val res = backendApi.syncMessages(s.serverUrl, limit = limit, force = force)
                loadEventsInternal(s.serverUrl)
                res
            }.onSuccess { res ->
                val skippedText = if (res.skippedNoiseMedia > 0) " (تم تجاهل ${res.skippedNoiseMedia} ملف تفريغ/مذكرة)" else ""
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        statusMessage = "تمت المزامنة: فحص ${res.processed} رسالة واستخراج ${res.extracted} موعد$skippedText"
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isLoading = false, errorMessage = err.message) }
            }
        }
    }

    fun cleanupNoise() {
        val s = _uiState.value.settings
        _uiState.update { it.copy(isLoading = true, errorMessage = null) }
        viewModelScope.launch {
            runCatching {
                val removed = backendApi.cleanupNoise(s.serverUrl)
                loadEventsInternal(s.serverUrl)
                removed
            }.onSuccess { removed ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        statusMessage = if (removed > 0) "تم تنظيف $removed عنصر غير مهم (تفريغات/سلايدات)" else "الجدول نظيف بالفعل!"
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isLoading = false, errorMessage = err.message) }
            }
        }
    }

    fun createManualEvent(event: StudyEvent) {
        val s = _uiState.value.settings
        _uiState.update { it.copy(isLoading = true, errorMessage = null) }
        viewModelScope.launch {
            runCatching {
                if (s.serverUrl.isNotBlank()) {
                    backendApi.createEvent(s.serverUrl, event)
                    loadEventsInternal(s.serverUrl)
                } else {
                    val localId = (System.currentTimeMillis() % 1000000).toInt()
                    val local = event.copy(
                        id = localId,
                        channelId = -1L,
                        messageId = System.currentTimeMillis(),
                        source = "manual"
                    )
                    val merged = listOf(local) + _uiState.value.events
                    store.saveCachedEvents(merged)
                    NotificationHelper.scheduleAllAlarms(getApplication(), merged, s)
                    _uiState.update { it.copy(events = merged) }
                }
            }.onSuccess {
                _uiState.update {
                    it.copy(isLoading = false, statusMessage = "تم إضافة الموعد وجدولة تنبيهاته بنجاح")
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isLoading = false, errorMessage = err.message) }
            }
        }
    }

    fun updateEvent(event: StudyEvent) {
        val s = _uiState.value.settings
        _uiState.update { it.copy(isLoading = true, errorMessage = null) }
        viewModelScope.launch {
            runCatching {
                if (event.id > 0 && s.serverUrl.isNotBlank()) {
                    backendApi.updateEvent(s.serverUrl, event)
                    loadEventsInternal(s.serverUrl)
                } else {
                    val updated = _uiState.value.events.map {
                        if (it.id == event.id && it.messageId == event.messageId) event else it
                    }
                    store.saveCachedEvents(updated)
                    NotificationHelper.scheduleAllAlarms(getApplication(), updated, s)
                    _uiState.update { it.copy(events = updated) }
                }
            }.onSuccess {
                _uiState.update {
                    it.copy(isLoading = false, statusMessage = "تم تحديث الموعد وإعادة ضبط المنبه")
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isLoading = false, errorMessage = err.message) }
            }
        }
    }

    fun toggleEventDone(event: StudyEvent) {
        val s = _uiState.value.settings
        val newDone = !event.isDone
        val app = getApplication<Application>()
        if (newDone) {
            runCatching { NotificationHelper.cancelEventAlarms(app, event) }
        }
        viewModelScope.launch {
            val optimistic = _uiState.value.events.map {
                if (it.id == event.id && it.messageId == event.messageId) it.copy(isDone = newDone, isUrgent = if (newDone) false else it.isUrgent) else it
            }
            store.saveCachedEvents(optimistic)
            runCatching { NotificationHelper.scheduleAllAlarms(app, optimistic, s) }
            _uiState.update {
                it.copy(
                    events = optimistic,
                    statusMessage = if (newDone) "تم تعليم الموعد كمُنجز وإلغاء منبهه" else "تمت إعادة الموعد إلى القائمة النشطة"
                )
            }
            runCatching {
                if (event.id > 0 && s.serverUrl.isNotBlank()) {
                    backendApi.toggleEventDone(s.serverUrl, event.id, newDone)
                    loadEventsInternal(s.serverUrl)
                }
            }
        }
    }

    fun updateNotificationSettings(
        notificationsEnabled: Boolean,
        alertMinutes: Int,
        eveningExamReminder: Boolean,
        morningDigestEnabled: Boolean
    ) {
        val updated = _uiState.value.settings.copy(
            notificationsEnabled = notificationsEnabled,
            alertMinutesBefore = alertMinutes.coerceIn(5, 180),
            eveningExamReminder = eveningExamReminder,
            morningDigestEnabled = morningDigestEnabled
        )
        store.saveSettings(updated)
        val app = getApplication<Application>()
        val scheduledCount = runCatching {
            NotificationHelper.scheduleAllAlarms(app, _uiState.value.events, updated)
        }.getOrDefault(0)
        _uiState.update {
            it.copy(
                settings = updated,
                statusMessage = if (notificationsEnabled) {
                    "تم حفظ إعدادات التنبيهات وتنشيط $scheduledCount منبه"
                } else {
                    "تم إيقاف التنبيهات المجدولة"
                }
            )
        }
    }

    fun sendTestNotification() {
        val app = getApplication<Application>()
        NotificationHelper.sendTestNotification(app)
        _uiState.update { it.copy(statusMessage = "تم إرسال تنبيه تجريبي على جهازك الآن") }
    }

    fun deleteEvent(event: StudyEvent) {
        val s = _uiState.value.settings
        val app = getApplication<Application>()
        runCatching { NotificationHelper.cancelEventAlarms(app, event) }
        viewModelScope.launch {
            runCatching {
                if (event.id > 0 && s.serverUrl.isNotBlank()) {
                    backendApi.deleteEvent(s.serverUrl, event.id)
                }
            }
            val updated = _uiState.value.events.filterNot { it.id == event.id && it.messageId == event.messageId }
            store.saveCachedEvents(updated)
            _uiState.update { it.copy(events = updated, statusMessage = "تم حذف الموعد وإلغاء منبهه") }
        }
    }

    private suspend fun loadEventsInternal(serverUrl: String) {
        val events = backendApi.getEvents(serverUrl)
        store.saveCachedEvents(events)
        val app = getApplication<Application>()
        runCatching {
            NotificationHelper.scheduleAllAlarms(app, events, _uiState.value.settings)
        }
        _uiState.update { it.copy(events = events) }
    }

    fun analyzeMultimodalContent(
        channelTitle: String,
        rawMessage: String,
        fileBytes: ByteArray?,
        mimeType: String?
    ) {
        val s = _uiState.value.settings
        _uiState.update { it.copy(isLoading = true, errorMessage = null, pendingSharedText = null) }
        viewModelScope.launch {
            runCatching {
                if (s.serverUrl.isNotBlank()) {
                    backendApi.analyzeFile(s.serverUrl, channelTitle, rawMessage, fileBytes, mimeType)
                    val refreshed = backendApi.getEvents(s.serverUrl)
                    store.saveCachedEvents(refreshed)
                    refreshed
                } else {
                    if (s.geminiApiKey.isBlank()) {
                        throw IllegalArgumentException("يرجى إدخال Gemini API Key في الإعدادات أولاً")
                    }
                    val extracted = geminiDirect.analyzeMultimodal(s.geminiApiKey, channelTitle, rawMessage, fileBytes, mimeType)
                    val merged = extracted + _uiState.value.events
                    store.saveCachedEvents(merged)
                    merged
                }
            }.onSuccess { updatedList ->
                val app = getApplication<Application>()
                runCatching {
                    NotificationHelper.scheduleAllAlarms(app, updatedList, s)
                }
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        events = updatedList,
                        statusMessage = "تم التحليل وتحديث الجدول والمنبهات بنجاح"
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isLoading = false, errorMessage = err.message) }
            }
        }
    }

    fun checkAppReleases() {
        val current = _uiState.value.installedVersion
        _uiState.update { it.copy(checkingUpdates = true, updateCheckError = null) }
        viewModelScope.launch {
            runCatching {
                updaterClient.fetchReleases(current)
            }.onSuccess { list ->
                val latest = list.firstOrNull()
                val msg = when {
                    latest == null -> "لا توجد إصدارات منشورة حالياً على GitHub"
                    latest.isNewer -> "يتوفر تحديث جديد (${latest.tagName})!"
                    else -> "أنت تستخدم أحدث إصدار بالفعل (v$current)"
                }
                _uiState.update {
                    it.copy(
                        checkingUpdates = false,
                        releases = list,
                        statusMessage = msg
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        checkingUpdates = false,
                        updateCheckError = err.message ?: "تعذر فحص الإصدارات"
                    )
                }
            }
        }
    }

    fun downloadAndInstallRelease(release: AppReleaseInfo) {
        val app = getApplication<Application>()
        _uiState.update {
            it.copy(
                downloadingTag = release.tagName,
                downloadProgress = 0,
                updateCheckError = null,
                errorMessage = null
            )
        }
        viewModelScope.launch {
            val dest = File(File(app.cacheDir, "updates"), "StudyAlert-${release.tagName}.apk")
            runCatching {
                updaterClient.downloadApk(release.downloadUrl, dest) { pct ->
                    _uiState.update { st -> st.copy(downloadProgress = pct) }
                }
            }.onSuccess { file ->
                _uiState.update {
                    it.copy(
                        downloadingTag = null,
                        downloadProgress = 100,
                        downloadedApkPath = file.absolutePath,
                        downloadedTag = release.tagName,
                        statusMessage = "تم تحميل الإصدار ${release.tagName} بنجاح"
                    )
                }
                if (AppUpdaterClient.canInstallPackages(app)) {
                    AppUpdaterClient.launchInstaller(app, file)
                } else {
                    AppUpdaterClient.openInstallPermissionSettings(app)
                    _uiState.update {
                        it.copy(statusMessage = "فعّل إذن التثبيت من هذا المصدر ثم اضغط (تثبيت الملف المحمّل)")
                    }
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        downloadingTag = null,
                        downloadProgress = 0,
                        updateCheckError = err.message ?: "فشل تحميل حزمة APK"
                    )
                }
            }
        }
    }

    fun triggerPendingInstall() {
        val app = getApplication<Application>()
        val path = _uiState.value.downloadedApkPath ?: return
        val file = File(path)
        if (!file.exists()) {
            _uiState.update { it.copy(downloadedApkPath = null, errorMessage = "ملف التحديث غير موجود، أعد التحميل") }
            return
        }
        if (!AppUpdaterClient.canInstallPackages(app)) {
            AppUpdaterClient.openInstallPermissionSettings(app)
            return
        }
        if (!AppUpdaterClient.launchInstaller(app, file)) {
            _uiState.update { it.copy(errorMessage = "تعذر فتح شاشة التثبيت") }
        }
    }
}
