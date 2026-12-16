package dev.jetstream.app

import android.app.Application
import dev.jetstream.app.agent.AgentRuntime
import dev.jetstream.app.settings.SettingsStore
import dev.jetstream.app.voice.VoiceIdentity
import dev.jetstream.app.bridge.BridgeServer
import dev.jetstream.core.agent.Shortcuts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.security.SecureRandom

class JetStreamApp : Application() {
    lateinit var settings: SettingsStore
        private set
    lateinit var shortcuts: Shortcuts
        private set
    lateinit var voice: VoiceIdentity
        private set
    lateinit var runtime: AgentRuntime
        private set

    override fun onCreate() {
        super.onCreate()
        settings = SettingsStore(this)
        // Shared preferences are the one place data_extraction_rules.xml already keeps out of backups and transfers.
        val saved = getSharedPreferences("jetstream_shortcuts", MODE_PRIVATE)
        shortcuts = Shortcuts(saved.getString("runs", null)) { saved.edit().putString("runs", it).apply() }
        voice = VoiceIdentity(this)
        runtime = AgentRuntime(this, settings, shortcuts, voice)
        val bridge = BridgeServer(runtime) { settings.settings.value.pcBridgeToken }
        CoroutineScope(Dispatchers.Default).launch {
            settings.settings.map { it.pcBridge }.distinctUntilChanged().collect { on ->
                if (on && settings.settings.value.pcBridgeToken.isEmpty()) {
                    val token = ByteArray(16).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
                    settings.update { it.copy(pcBridgeToken = token) }
                }
                if (on) bridge.start() else bridge.stop()
            }
        }
    }
}
