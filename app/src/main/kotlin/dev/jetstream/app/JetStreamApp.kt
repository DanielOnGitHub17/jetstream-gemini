package dev.jetstream.app

import android.app.Application
import dev.jetstream.app.agent.AgentRuntime
import dev.jetstream.app.settings.SettingsStore

class JetStreamApp : Application() {
    lateinit var settings: SettingsStore
        private set
    lateinit var runtime: AgentRuntime
        private set

    override fun onCreate() {
        super.onCreate()
        settings = SettingsStore(this)
        runtime = AgentRuntime(this, settings)
    }
}
