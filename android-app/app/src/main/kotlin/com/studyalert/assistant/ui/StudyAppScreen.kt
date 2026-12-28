package com.studyalert.assistant.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddAlert
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.studyalert.assistant.data.AuthStep
import com.studyalert.assistant.data.StudyEvent
import com.studyalert.assistant.notifications.NotificationHelper
import java.time.LocalDate
import java.time.temporal.ChronoUnit

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudyAppScreen(viewModel: StudyViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var selectedTab by remember { mutableIntStateOf(0) }
    var showAnalyzeDialog by remember { mutableStateOf(false) }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    ),
                    title = {
                        Column {
                            Text(
                                text = "مساعد المحاضرات الذكي",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                val connected = state.authStep == AuthStep.AUTHORIZED
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(
                                            if (connected) MaterialTheme.colorScheme.tertiary
                                            else MaterialTheme.colorScheme.error
                                        )
                                )
                                Text(
                                    text = if (connected) {
                                        "متصل بالسحابة • ${state.monitoredCount} قناة مراقبة"
                                    } else {
                                        "يرجى إكمال الربط في الإعدادات والقنوات"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = { viewModel.syncNow() }) {
                            Icon(
                                Icons.Default.Refresh,
                                contentDescription = "مزامنة",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                )
            },
            floatingActionButton = {
                if (selectedTab == 0) {
                    FloatingActionButton(
                        onClick = { showAnalyzeDialog = true },
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ) {
                        Icon(Icons.Default.AddAlert, contentDescription = "تحليل ملف أو رسالة")
                    }
                }
            },
            bottomBar = {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                    NavigationBarItem(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        icon = { Icon(Icons.Default.CalendarMonth, contentDescription = null) },
                        label = { Text("جدولي") }
                    )
                    NavigationBarItem(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        icon = { Icon(Icons.Default.Forum, contentDescription = null) },
                        label = { Text("القنوات") }
                    )
                    NavigationBarItem(
                        selected = selectedTab == 2,
                        onClick = { selectedTab = 2 },
                        icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                        label = { Text("الإعدادات") }
                    )
                }
            }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (state.isLoading) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                state.errorMessage?.let { err ->
                    BannerCard(
                        text = err,
                        isError = true,
                        onDismiss = { viewModel.clearMessages() }
                    )
                }

                state.statusMessage?.let { msg ->
                    BannerCard(
                        text = msg,
                        isError = false,
                        onDismiss = { viewModel.clearMessages() }
                    )
                }

                when (selectedTab) {
                    0 -> ScheduleTab(
                        events = state.events,
                        onSync = { viewModel.syncNow() },
                        onDelete = { viewModel.deleteEvent(it) },
                        onOpenSettings = { selectedTab = 2 }
                    )
                    1 -> ChannelsAndLoginTab(
                        state = state,
                        viewModel = viewModel,
                        onOpenSettings = { selectedTab = 2 }
                    )
                    2 -> SettingsTab(state = state, viewModel = viewModel)
                }
            }
        }

        if (showAnalyzeDialog || state.pendingSharedText != null) {
            DirectAnalyzeDialog(
                initialMessage = state.pendingSharedText.orEmpty(),
                onDismiss = {
                    showAnalyzeDialog = false
                    viewModel.clearPendingSharedText()
                },
                onAnalyze = { ch, msg, bytes, mime ->
                    showAnalyzeDialog = false
                    viewModel.analyzeMultimodalContent(ch, msg, bytes, mime)
                }
            )
        }
    }
}

@Composable
private fun BannerCard(text: String, isError: Boolean, onDismiss: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (isError) MaterialTheme.colorScheme.errorContainer
            else MaterialTheme.colorScheme.primaryContainer
        ),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = text,
                color = if (isError) MaterialTheme.colorScheme.onErrorContainer
                else MaterialTheme.colorScheme.onPrimaryContainer,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onDismiss) {
                Text(if (isError) "إغلاق" else "حسناً")
            }
        }
    }
}

@Composable
private fun ScheduleTab(
    events: List<StudyEvent>,
    onSync: () -> Unit,
    onDelete: (StudyEvent) -> Unit,
    onOpenSettings: () -> Unit
) {
    var selectedFilter by remember { mutableStateOf("all") }

    val urgentEvents = remember(events) { events.filter { it.isUrgent } }
    val otherEvents = remember(events) { events.filterNot { it.isUrgent } }

    val filtered = remember(events, selectedFilter) {
        events.filter { ev ->
            when (selectedFilter) {
                "urgent" -> ev.isUrgent
                "all" -> true
                else -> ev.eventType == selectedFilter
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            SummaryStatCard(
                label = "إجمالي المواعيد",
                value = events.size.toString(),
                accent = MaterialTheme.colorScheme.primary,
                onClick = { selectedFilter = "all" },
                modifier = Modifier.weight(1f)
            )
            SummaryStatCard(
                label = "عاجل (٣–٥ أيام)",
                value = urgentEvents.size.toString(),
                accent = MaterialTheme.colorScheme.error,
                onClick = { selectedFilter = "urgent" },
                modifier = Modifier.weight(1f)
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(
                "all" to "الكل",
                "urgent" to "🚨 العاجل (٣–٥ أيام)",
                "lecture" to "محاضرات",
                "exam" to "امتحانات",
                "assignment" to "تكاليف"
            ).forEach { (key, label) ->
                FilterChip(
                    selected = selectedFilter == key,
                    onClick = { selectedFilter = key },
                    label = { Text(label) }
                )
            }
        }

        if (filtered.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(28.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(
                    Icons.Default.CalendarMonth,
                    contentDescription = null,
                    modifier = Modifier.size(56.dp),
                    tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
                )
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "لا توجد مواعيد في هذا التصنيف حالياً",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "تأكد من حفظ مفاتيحك في الإعدادات واختيار قنواتك في تبويب القنوات ثم اضغط مزامنة.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = onSync) {
                        Text("مزامنة الآن")
                    }
                    OutlinedButton(onClick = onOpenSettings) {
                        Text("الإعدادات")
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item { Spacer(modifier = Modifier.height(4.dp)) }

                if (selectedFilter == "all") {
                    if (urgentEvents.isNotEmpty()) {
                        item(key = "urgent_header") {
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f)
                                ),
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(14.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "🚨 القسم العاجل (خلال ٣–٥ أيام قادمة)",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.error
                                        )
                                        TagPill(
                                            text = "${urgentEvents.size} مهام",
                                            container = MaterialTheme.colorScheme.error,
                                            content = MaterialTheme.colorScheme.onError
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = "جداول الاختبارات القريبة، المحاضرات القادمة، التأجيلات والمهام المهمة",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        items(urgentEvents, key = { "u_${it.channelId}_${it.messageId}_${it.id}" }) { ev ->
                            EventCard(ev, onDelete = { onDelete(ev) })
                        }
                    }

                    if (otherEvents.isNotEmpty()) {
                        item(key = "rest_header") {
                            Text(
                                text = "📅 باقي الجدول والمواعيد",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)
                            )
                        }
                        items(otherEvents, key = { "o_${it.channelId}_${it.messageId}_${it.id}" }) { ev ->
                            EventCard(ev, onDelete = { onDelete(ev) })
                        }
                    }
                } else {
                    items(filtered, key = { "f_${it.channelId}_${it.messageId}_${it.id}" }) { ev ->
                        EventCard(ev, onDelete = { onDelete(ev) })
                    }
                }

                item { Spacer(modifier = Modifier.height(84.dp)) }
            }
        }
    }
}

@Composable
private fun SummaryStatCard(
    label: String,
    value: String,
    accent: Color,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(16.dp),
        modifier = if (onClick != null) modifier.clickable { onClick() } else modifier
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = accent
            )
        }
    }
}

@Composable
private fun EventCard(event: StudyEvent, onDelete: () -> Unit) {
    val todayDate = remember { LocalDate.now() }
    val today = remember { todayDate.toString() }
    val isPast = !event.date.isNullOrBlank() && event.date < today
    val dayLabel = remember(event.date) {
        val d = event.date
        if (d.isNullOrBlank()) null
        else {
            val diff = runCatching { ChronoUnit.DAYS.between(todayDate, LocalDate.parse(d)) }.getOrNull()
            when {
                diff == null -> null
                diff < 0 -> "منتهي"
                diff == 0L -> "اليوم"
                diff == 1L -> "غداً"
                diff == 2L -> "بعد يومين"
                diff in 3L..5L -> "بعد $diff أيام"
                else -> null
            }
        }
    }

    val accent = when {
        isPast -> MaterialTheme.colorScheme.outline
        event.isUrgent -> MaterialTheme.colorScheme.error
        event.eventType == "exam" -> Color(0xFFF59E0B)
        event.eventType == "assignment" -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.primary
    }

    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (isPast) MaterialTheme.colorScheme.surface.copy(alpha = 0.72f)
            else MaterialTheme.colorScheme.surface
        ),
        shape = RoundedCornerShape(18.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = if (isPast) 0.dp else 1.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .width(5.dp)
                    .height(140.dp)
                    .background(accent)
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = event.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (event.isUrgent && !isPast) {
                            Icon(
                                Icons.Default.Warning,
                                contentDescription = "عاجل",
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        IconButton(
                            onClick = onDelete,
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                Icons.Default.DeleteOutline,
                                contentDescription = "حذف",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (dayLabel != null) {
                        TagPill(
                            text = dayLabel,
                            container = when (dayLabel) {
                                "اليوم" -> Color(0xFFDCFCE7)
                                "غداً" -> MaterialTheme.colorScheme.primaryContainer
                                else -> MaterialTheme.colorScheme.surfaceVariant
                            },
                            content = when (dayLabel) {
                                "اليوم" -> Color(0xFF166534)
                                "غداً" -> MaterialTheme.colorScheme.onPrimaryContainer
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                    TagPill(text = event.course, container = MaterialTheme.colorScheme.primaryContainer, content = MaterialTheme.colorScheme.onPrimaryContainer)
                    TagPill(text = translateType(event.eventType), container = MaterialTheme.colorScheme.surfaceVariant, content = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                Spacer(modifier = Modifier.height(10.dp))
                if (!event.date.isNullOrBlank() || !event.startTime.isNullOrBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (!event.date.isNullOrBlank()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Event, contentDescription = null, modifier = Modifier.size(15.dp), tint = accent)
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(event.date, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        if (!event.startTime.isNullOrBlank()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Schedule, contentDescription = null, modifier = Modifier.size(15.dp), tint = accent)
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = if (!event.endTime.isNullOrBlank()) "${event.startTime} - ${event.endTime}" else event.startTime,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }

                if (!event.locationOrLink.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.LocationOn, contentDescription = null, modifier = Modifier.size(15.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(event.locationOrLink, style = MaterialTheme.typography.bodySmall)
                    }
                }

                if (event.notes.isNotBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = event.notes,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "المصدر: ${event.channelTitle}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun TagPill(text: String, container: Color, content: Color) {
    Surface(
        color = container,
        shape = RoundedCornerShape(999.dp)
    ) {
        Text(
            text = text,
            color = content,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

private fun translateType(type: String): String = when (type) {
    "lecture" -> "محاضرة"
    "exam" -> "امتحان"
    "assignment" -> "تكليف"
    "cancellation" -> "تأجيل / إلغاء"
    else -> "إعلان"
}

@Composable
private fun ChannelsAndLoginTab(
    state: StudyUiState,
    viewModel: StudyViewModel,
    onOpenSettings: () -> Unit
) {
    var phone by remember(state.settings.phone) { mutableStateOf(state.settings.phone) }
    var otpCode by remember { mutableStateOf("") }
    var twoFactorPass by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        when (state.authStep) {
            AuthStep.NEED_KEYS -> {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "أدخل مفاتيحك أولاً",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            "انتقل إلى تبويب الإعدادات لإدخال Gemini API Key و Telegram API ID و API Hash ثم عد إلى هنا لتسجيل دخولك.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(onClick = onOpenSettings, modifier = Modifier.fillMaxWidth()) {
                            Text("فتح الإعدادات")
                        }
                    }
                }
            }
            AuthStep.NEED_PHONE, AuthStep.NEED_CODE, AuthStep.NEED_2FA -> {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .padding(18.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            "تسجيل الدخول إلى تليجرام",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            "تُحفظ جلستك بأمان في السحابة لمرة واحدة فقط لقراءة قنواتك الخاصة والصور وملفات PDF تلقائياً.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = phone,
                            onValueChange = { phone = it },
                            label = { Text("رقم الهاتف مع رمز الدولة (+967...)") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            onClick = { viewModel.sendLoginCode(phone) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("إرسال رمز التحقق")
                        }

                        if (state.authStep == AuthStep.NEED_CODE || state.authStep == AuthStep.NEED_2FA) {
                            OutlinedTextField(
                                value = otpCode,
                                onValueChange = { otpCode = it },
                                label = { Text("رمز التحقق من تليجرام") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.fillMaxWidth()
                            )
                            if (state.authStep == AuthStep.NEED_2FA) {
                                OutlinedTextField(
                                    value = twoFactorPass,
                                    onValueChange = { twoFactorPass = it },
                                    label = { Text("كلمة مرور التحقق بخطوتين (2FA)") },
                                    visualTransformation = PasswordVisualTransformation(),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            Button(
                                onClick = { viewModel.verifyLoginCode(otpCode, twoFactorPass) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("تأكيد تسجيل الدخول")
                            }
                        }
                    }
                }
            }
            AuthStep.AUTHORIZED -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            "اختر قنواتك الدراسية",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    OutlinedButton(onClick = { viewModel.loadChannels() }) {
                        Text("تحديث")
                    }
                }

                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(state.channels, key = { it.id }) { ch ->
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { viewModel.toggleChannelSelection(ch.id) }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = ch.isMonitored,
                                    onCheckedChange = { viewModel.toggleChannelSelection(ch.id) }
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(ch.title, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        text = if (ch.isPrivate) "قناة خاصة" else "@${ch.username}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                Button(
                    onClick = { viewModel.saveSelectedChannels() },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                ) {
                    Text("حفظ القنوات وبدء المراقبة 24/7")
                }
            }
        }
    }
}

@Composable
private fun SettingsTab(state: StudyUiState, viewModel: StudyViewModel) {
    val context = LocalContext.current
    var apiId by remember(state.settings.telegramApiId) { mutableStateOf(state.settings.telegramApiId) }
    var apiHash by remember(state.settings.telegramApiHash) { mutableStateOf(state.settings.telegramApiHash) }
    var geminiKey by remember(state.settings.geminiApiKey) { mutableStateOf(state.settings.geminiApiKey) }
    var groqKey by remember(state.settings.groqApiKey) { mutableStateOf(state.settings.groqApiKey) }
    var openRouterKey by remember(state.settings.openRouterApiKey) { mutableStateOf(state.settings.openRouterApiKey) }
    var alertMinutes by remember(state.settings.alertMinutesBefore) {
        mutableStateOf(state.settings.alertMinutesBefore.toString())
    }
    var notificationsEnabled by remember(state.settings.notificationsEnabled) {
        mutableStateOf(state.settings.notificationsEnabled)
    }
    var eveningExamReminder by remember(state.settings.eveningExamReminder) {
        mutableStateOf(state.settings.eveningExamReminder)
    }
    var morningDigestEnabled by remember(state.settings.morningDigestEnabled) {
        mutableStateOf(state.settings.morningDigestEnabled)
    }
    var serverUrl by remember(state.settings.serverUrl) { mutableStateOf(state.settings.serverUrl) }

    var hasNotifPerm by remember { mutableStateOf(NotificationHelper.hasNotificationPermission(context)) }
    val hasExactAlarm = NotificationHelper.canScheduleExactAlarms(context)
    val notifLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotifPerm = granted
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Pro Notification Settings Card
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Notifications, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        "نظام التنبيهات الاحترافي",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }

                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TagPill(
                        text = if (hasNotifPerm) "إشعارات النظام: مفعلة ✓" else "إشعارات النظام: تحتاج إذن!",
                        container = if (hasNotifPerm) Color(0xFFDCFCE7) else MaterialTheme.colorScheme.errorContainer,
                        content = if (hasNotifPerm) Color(0xFF166534) else MaterialTheme.colorScheme.error
                    )
                    TagPill(
                        text = if (hasExactAlarm) "المنبه الدقيق: مفعل ✓" else "المنبه الدقيق: اختياري",
                        container = if (hasExactAlarm) Color(0xFFDCFCE7) else MaterialTheme.colorScheme.surfaceVariant,
                        content = if (hasExactAlarm) Color(0xFF166534) else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (!hasNotifPerm && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    OutlinedButton(
                        onClick = { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("تفعيل إذن الإشعارات الآن")
                    }
                }
                if (!hasExactAlarm && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                                    data = Uri.parse("package:${context.packageName}")
                                }
                                context.startActivity(intent)
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("منح صلاحية المنبه الدقيق في النظام")
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("تفعيل التنبيهات المجدولة", modifier = Modifier.weight(1f))
                    Switch(checked = notificationsEnabled, onCheckedChange = { notificationsEnabled = it })
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("تذكير ليلة الاختبار والمهمة (8:00 م)", modifier = Modifier.weight(1f))
                    Switch(checked = eveningExamReminder, onCheckedChange = { eveningExamReminder = it })
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("الملخص الصباحي اليومي (7:00 ص)", modifier = Modifier.weight(1f))
                    Switch(checked = morningDigestEnabled, onCheckedChange = { morningDigestEnabled = it })
                }

                Text(
                    "موعد التذكير قبل المحاضرة:",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(15, 30, 45, 60).forEach { mins ->
                        FilterChip(
                            selected = alertMinutes.toIntOrNull() == mins,
                            onClick = { alertMinutes = mins.toString() },
                            label = { Text("$mins د") }
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            viewModel.updateNotificationSettings(
                                notificationsEnabled = notificationsEnabled,
                                alertMinutes = alertMinutes.toIntOrNull() ?: 30,
                                eveningExamReminder = eveningExamReminder,
                                morningDigestEnabled = morningDigestEnabled
                            )
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("حفظ التنبيهات")
                    }
                    OutlinedButton(
                        onClick = { viewModel.sendTestNotification() },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("تجربة تنبيه")
                    }
                }
            }
        }

        // 2. App Releases & In-App Updater Card
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.SystemUpdate, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        "إصدارات وتحديثات التطبيق",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }

                val latestRelease = state.releases.firstOrNull()
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TagPill(
                        text = "المثبت: v${state.installedVersion}",
                        container = MaterialTheme.colorScheme.primaryContainer,
                        content = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    if (latestRelease != null) {
                        TagPill(
                            text = if (latestRelease.isNewer) {
                                "متاح تحديث: ${latestRelease.tagName}"
                            } else {
                                "محدّث (${latestRelease.tagName}) ✓"
                            },
                            container = if (latestRelease.isNewer) Color(0xFFFEF3C7) else Color(0xFFDCFCE7),
                            content = if (latestRelease.isNewer) Color(0xFF92400E) else Color(0xFF166534)
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { viewModel.checkAppReleases() },
                        enabled = !state.checkingUpdates && state.downloadingTag == null,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (state.checkingUpdates) "جاري الفحص..." else "فحص الإصدارات")
                    }
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                val base = serverUrl.trim().trimEnd('/')
                                val url = if (base.isNotBlank()) "$base/download/app-release.apk"
                                else "https://github.com/Alssaedy50/study-alert-assistant/releases/latest"
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                            }
                        }
                    ) {
                        Text("السحابة")
                    }
                }

                if (state.checkingUpdates) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                state.downloadingTag?.let { tag ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "جاري تحميل $tag: ${state.downloadProgress}%",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        LinearProgressIndicator(
                            progress = { (state.downloadProgress / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                if (!state.downloadedApkPath.isNullOrBlank()) {
                    Button(
                        onClick = { viewModel.triggerPendingInstall() },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("تثبيت ${state.downloadedTag ?: "التحديث"} المحمّل الآن")
                    }
                }

                state.updateCheckError?.let { err ->
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                state.releases.forEachIndexed { index, rel ->
                    val sizeMb = if (rel.sizeBytes > 0) {
                        String.format(java.util.Locale.US, "%.1f MB", rel.sizeBytes / (1024.0 * 1024.0))
                    } else {
                        "APK"
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${rel.tagName}${if (index == 0) " (الأحدث)" else ""}",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = "${rel.publishedDate} • $sizeMb",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Button(
                                        onClick = { viewModel.downloadAndInstallRelease(rel) },
                                        enabled = state.downloadingTag == null
                                    ) {
                                        Text("تحميل")
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            runCatching {
                                                context.startActivity(
                                                    Intent(Intent.ACTION_VIEW, Uri.parse(rel.downloadUrl))
                                                )
                                            }
                                        }
                                    ) {
                                        Text("رابط")
                                    }
                                }
                            }
                            if (rel.notes.isNotBlank()) {
                                Text(
                                    text = rel.notes.take(160),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }

        // 3. Keys & Server Config Card
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    "مفاتيح الربط والذكاء الاصطناعي",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                OutlinedTextField(
                    value = apiId,
                    onValueChange = { apiId = it },
                    label = { Text("Telegram API ID") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = apiHash,
                    onValueChange = { apiHash = it },
                    label = { Text("Telegram API Hash") },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = geminiKey,
                    onValueChange = { geminiKey = it },
                    label = { Text("Gemini API Key (الأساسي)") },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = groqKey,
                    onValueChange = { groqKey = it },
                    label = { Text("Groq API Key (احتياطي سريع — اختياري)") },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = openRouterKey,
                    onValueChange = { openRouterKey = it },
                    label = { Text("OpenRouter API Key (احتياطي — اختياري)") },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = alertMinutes,
                    onValueChange = { alertMinutes = it },
                    label = { Text("التنبيه قبل المحاضرة (بالدقائق)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = serverUrl,
                    onValueChange = { serverUrl = it },
                    label = { Text("رابط الخادم السحابي") },
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(4.dp))
                Button(
                    onClick = {
                        viewModel.saveAllKeys(
                            serverUrl = serverUrl,
                            apiId = apiId,
                            apiHash = apiHash,
                            geminiKey = geminiKey,
                            groqKey = groqKey,
                            openRouterKey = openRouterKey,
                            alertMinutes = alertMinutes.toIntOrNull() ?: 30
                        )
                    },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                ) {
                    Text("حفظ المفاتيح في السحابة")
                }
            }
        }

        // 3. Telegram Anti-Ban Guarantee & AI Model Roles Card
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Security, contentDescription = null, tint = MaterialTheme.colorScheme.tertiary)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        "أمان حساب تليجرام (حماية من الحظر)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    "• وضع قراءة فقط للقنوات التي أنت مشترك فيها أصلاً بدون إرسال رسائل أو انضمام تلقائي.\n" +
                        "• جلسة واحدة محفوظة سحابياً + منع إعادة فحص الرسائل القديمة + تهدئة تلقائية عند FloodWait.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Info, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        "أقوى نماذج الذكاء الاصطناعي وحدودها",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    "• Gemini (الأساسي): يبدأ بـ gemini-4-neon و gemini-4-carbon بأعلى دقة للصور وPDF (ultra_high/high)، وينتقل تلقائياً لـ gemini-helium و gemini-4-hydrogen.\n" +
                        "• Groq (احتياطي 1): qwen/qwen3.8-27b للصور + openai/gpt-oss-120b للنصوص وPDF/Word المستخرج.\n" +
                        "• OpenRouter (احتياطي 2): gemma-4-31b-it:free و nemotron-3.5-super-vl و nemotron-3-ultra-550b.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(modifier = Modifier.height(24.dp))
    }
}

@Composable
private fun DirectAnalyzeDialog(
    initialMessage: String = "",
    onDismiss: () -> Unit,
    onAnalyze: (String, String, ByteArray?, String?) -> Unit
) {
    val context = LocalContext.current
    var channelName by remember { mutableStateOf("جدول الدراسة") }
    var messageText by remember(initialMessage) { mutableStateOf(initialMessage) }
    var selectedBytes by remember { mutableStateOf<ByteArray?>(null) }
    var selectedMime by remember { mutableStateOf<String?>(null) }
    var selectedLabel by remember { mutableStateOf<String?>(null) }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val mime = context.contentResolver.getType(uri) ?: "application/pdf"
            val bytes = runCatching {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }.getOrNull()
            if (bytes != null) {
                selectedBytes = bytes
                selectedMime = mime
                selectedLabel = "تم اختيار مرفق (${bytes.size / 1024} KB)"
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("تحليل رسالة أو صورة أو PDF/Word") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = channelName,
                    onValueChange = { channelName = it },
                    label = { Text("اسم القناة / المادة") },
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(
                    onClick = {
                        filePicker.launch(
                            arrayOf(
                                "image/*",
                                "application/pdf",
                                "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                            )
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(selectedLabel ?: "إرفاق صورة جدول أو PDF أو Word (اختياري)")
                }
                OutlinedTextField(
                    value = messageText,
                    onValueChange = { messageText = it },
                    label = { Text("نص الرسالة أو ملاحظات") },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onAnalyze(channelName, messageText, selectedBytes, selectedMime) },
                enabled = messageText.isNotBlank() || selectedBytes != null
            ) {
                Text("تحليل وإضافة للجدول")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("إلغاء")
            }
        }
    )
}
