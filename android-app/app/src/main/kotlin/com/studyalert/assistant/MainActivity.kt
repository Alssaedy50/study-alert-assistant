package com.studyalert.assistant

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import com.studyalert.assistant.ui.StudyAppScreen
import com.studyalert.assistant.ui.StudyViewModel
import com.studyalert.assistant.ui.theme.StudyAlertTheme

class MainActivity : ComponentActivity() {
    private var sharedViewModel: StudyViewModel? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching { enableEdgeToEdge() }

        val app = application
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return StudyViewModel(app) as T
            }
        }

        setContent {
            StudyAlertTheme {
                val vm: StudyViewModel = viewModel(factory = factory)
                sharedViewModel = vm

                val permissionLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission()
                ) { _ -> }

                LaunchedEffect(Unit) {
                    handleIncomingIntent(intent, vm)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        val granted = ContextCompat.checkSelfPermission(
                            this@MainActivity,
                            Manifest.permission.POST_NOTIFICATIONS
                        ) == PackageManager.PERMISSION_GRANTED
                        if (!granted) {
                            runCatching {
                                permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        }
                    }
                }

                StudyAppScreen(viewModel = vm)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        sharedViewModel?.let { handleIncomingIntent(intent, it) }
    }

    private fun handleIncomingIntent(intent: Intent?, vm: StudyViewModel) {
        if (intent?.action != Intent.ACTION_SEND) return
        val type = intent.type ?: return
        val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()

        if (type == "text/plain") {
            if (sharedText.isNotBlank()) {
                vm.handleSharedMessage(sharedText)
            }
            return
        }

        if (type.startsWith("image/") || type == "application/pdf") {
            @Suppress("DEPRECATION")
            val streamUri = intent.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM) ?: return
            val bytes = runCatching {
                contentResolver.openInputStream(streamUri)?.use { it.readBytes() }
            }.getOrNull() ?: return
            vm.analyzeMultimodalContent("ملف/صورة من تليجرام", sharedText, bytes, type)
        }
    }
}
