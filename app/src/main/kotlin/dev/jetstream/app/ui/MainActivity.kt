package dev.jetstream.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.jetstream.app.JetStreamApp
import dev.jetstream.app.agent.SelfTest
import dev.jetstream.app.service.JetStreamAccessibilityService
import dev.jetstream.app.settings.Engine

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.dark(Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        val app = application as JetStreamApp
        setContent {
            JetStreamTheme {
                val state by app.runtime.state.collectAsStateWithLifecycle()
                val settings by app.settings.settings.collectAsStateWithLifecycle()
                val hasKey by app.settings.hasApiKey.collectAsStateWithLifecycle()
                val shortcutCount by app.shortcuts.count.collectAsStateWithLifecycle()
                val service by JetStreamAccessibilityService.connected.collectAsStateWithLifecycle()
                var micGranted by rememberSaveable { mutableStateOf(micGranted()) }
                var showSettings by rememberSaveable { mutableStateOf(false) }
                val requestMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
                    micGranted = it
                }
                LifecycleResumeEffect(Unit) {
                    micGranted = micGranted()
                    onPauseOrDispose { }
                }
                BackHandler(enabled = showSettings) { showSettings = false }

                if (showSettings) {
                    SettingsScreen(
                        settings = settings,
                        hasKey = hasKey,
                        shortcutCount = shortcutCount,
                        onChange = app.settings::update,
                        onSaveKey = { app.settings.setApiKey(it) },
                        onForgetShortcuts = app.shortcuts::clear,
                        onBack = { showSettings = false },
                        onSelfTest = { SelfTest.run(app.runtime) },
                        speechLanguages = app.runtime::speechLanguages,
                        onDownloadLanguage = app.runtime::downloadSpeechLanguage,
                        voice = app.voice,
                    )
                } else {
                    HomeScreen(
                        state = state,
                        checklist = Checklist(serviceOn = service != null, micGranted = micGranted, hasKey = hasKey, demo = settings.engine == Engine.DEMO, provider = settings.provider),
                        onEnableService = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                        onGrantMic = { requestMic.launch(Manifest.permission.RECORD_AUDIO) },
                        onSaveKey = { app.settings.setApiKey(it) },
                        onSend = app.runtime::submit,
                        onStop = app.runtime::stop,
                        onMic = app.runtime::micPressed,
                        onNewConversation = app.runtime::newConversation,
                        onOpenSettings = { showSettings = true },
                        onDemoMode = { on -> app.settings.update { it.copy(engine = if (on) Engine.DEMO else Engine.CLAUDE) } },
                        onProvider = { provider -> app.settings.update { it.copy(provider = provider) } },
                        onRunDemo = { app.runtime.runDemo(it) },
                        onConfirm = app.runtime::answerConfirmation,
                        onOffer = app.runtime::answerOffer,
                    )
                }
            }
        }
    }

    private fun micGranted() =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
}
