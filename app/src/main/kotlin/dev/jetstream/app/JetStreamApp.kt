package dev.jetstream.app

import android.app.Application
import dev.jetstream.app.agent.AgentRuntime
import dev.jetstream.app.settings.SettingsStore
import dev.jetstream.app.voice.VoiceIdentity
import dev.jetstream.core.agent.Shortcuts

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
    }
}
