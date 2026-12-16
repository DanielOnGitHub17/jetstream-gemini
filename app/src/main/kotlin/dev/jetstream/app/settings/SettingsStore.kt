package dev.jetstream.app.settings

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import dev.jetstream.core.agent.AgentConfig
import dev.jetstream.core.agent.Effort
import dev.jetstream.core.agent.Provider
import dev.jetstream.core.safety.RiskGate
import dev.jetstream.core.safety.SafetyPolicy
import dev.jetstream.core.screen.ScreenshotSizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** [DEMO] replaces the model with a fixed script, so the app can be tried without an API key. */
enum class Engine { CLAUDE, DEMO }

data class AppSettings(
    val engine: Engine = Engine.CLAUDE,
    val provider: Provider = Provider.ANTHROPIC,
    val model: String = AgentConfig.DEFAULT_MODEL,
    /** Any model name OpenRouter lists; it is sent as typed. */
    val openRouterModel: String = Provider.OPENROUTER.defaultModel,
    val effort: Effort = Effort.LOW,
    val fastMode: Boolean = false,
    val screenshotLongEdge: Int = ScreenshotSizer.DEFAULT_LONG_EDGE,
    val stepCap: Int = 40,
    val blockedApps: String = SafetyPolicy.DEFAULT_BLOCKED_PATTERNS.joinToString("\n"),
    val confirmRisky: Boolean = true,
    val riskyTerms: String = RiskGate.DEFAULT_TERMS.joinToString("\n"),
    val handsFree: Boolean = false,
    val keepListening: Boolean = true,
    val speakReplies: Boolean = true,
) {
    val activeModel: String
        get() = if (provider == Provider.OPENROUTER) openRouterModel.trim().ifEmpty { Provider.OPENROUTER.defaultModel } else model

    fun agentConfig() = AgentConfig(
        model = activeModel,
        provider = provider,
        effort = effort,
        fastMode = fastMode,
        screenshotLongEdge = screenshotLongEdge,
        stepCap = stepCap,
    )

    fun safetyPolicy() = SafetyPolicy(SafetyPolicy.parse(blockedApps))

    fun riskGate(): RiskGate? = if (confirmRisky) RiskGate(RiskGate.parse(riskyTerms)) else null
}

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("jetstream_settings", Context.MODE_PRIVATE)
    private val secrets = context.getSharedPreferences("jetstream_secrets", Context.MODE_PRIVATE)

    private val state = MutableStateFlow(load())
    val settings: StateFlow<AppSettings> get() = state

    private val keyPresent = MutableStateFlow(secrets.contains(slot(state.value.provider)))

    /** Whether a key is saved for the provider that is selected now. */
    val hasApiKey: StateFlow<Boolean> get() = keyPresent

    fun update(transform: (AppSettings) -> AppSettings) {
        state.update(transform)
        val s = state.value
        keyPresent.value = secrets.contains(slot(s.provider))
        prefs.edit()
            .putString("engine", s.engine.name)
            .putString("provider", s.provider.name)
            .putString("openRouterModel", s.openRouterModel)
            .putString("model", s.model)
            .putString("effort", s.effort.name)
            .putBoolean("fastMode", s.fastMode)
            .putInt("screenshotLongEdge", s.screenshotLongEdge)
            .putInt("stepCap", s.stepCap)
            .putString("blockedApps", s.blockedApps)
            .putBoolean("confirmRisky", s.confirmRisky)
            .putString("riskyTerms", s.riskyTerms)
            .putBoolean("handsFree", s.handsFree)
            .putBoolean("keepListening", s.keepListening)
            .putBoolean("speakReplies", s.speakReplies)
            .apply()
    }

    private fun load(): AppSettings {
        val d = AppSettings()
        return AppSettings(
            engine = runCatching { Engine.valueOf(prefs.getString("engine", d.engine.name)!!) }.getOrDefault(d.engine),
            provider = runCatching { Provider.valueOf(prefs.getString("provider", d.provider.name)!!) }.getOrDefault(d.provider),
            model = prefs.getString("model", d.model)!!.takeIf { it in AgentConfig.MODELS } ?: d.model,
            openRouterModel = prefs.getString("openRouterModel", d.openRouterModel)!!,
            effort = runCatching { Effort.valueOf(prefs.getString("effort", d.effort.name)!!) }.getOrDefault(d.effort),
            fastMode = prefs.getBoolean("fastMode", d.fastMode),
            screenshotLongEdge = prefs.getInt("screenshotLongEdge", d.screenshotLongEdge).coerceIn(640, 2576),
            stepCap = prefs.getInt("stepCap", d.stepCap).coerceIn(5, 100),
            blockedApps = prefs.getString("blockedApps", d.blockedApps)!!,
            confirmRisky = prefs.getBoolean("confirmRisky", d.confirmRisky),
            riskyTerms = prefs.getString("riskyTerms", d.riskyTerms)!!,
            handsFree = prefs.getBoolean("handsFree", d.handsFree),
            keepListening = prefs.getBoolean("keepListening", d.keepListening),
            speakReplies = prefs.getBoolean("speakReplies", d.speakReplies),
        )
    }

    /**
     * Each provider has its own key, so one is never sent to the other. The key is encrypted
     * with an AES-GCM key that never leaves the Android Keystore.
     */
    fun setApiKey(key: String?, provider: Provider = state.value.provider) {
        val trimmed = key?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            secrets.edit().remove(slot(provider)).apply()
        } else {
            val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, secretKey()) }
            val encoded = b64(cipher.iv) + ":" + b64(cipher.doFinal(trimmed.toByteArray()))
            secrets.edit().putString(slot(provider), encoded).apply()
        }
        keyPresent.value = secrets.contains(slot(state.value.provider))
    }

    fun apiKey(provider: Provider = state.value.provider): String? {
        val (iv, data) = secrets.getString(slot(provider), null)?.split(':')?.takeIf { it.size == 2 } ?: return null
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
            }
            String(cipher.doFinal(Base64.decode(data, Base64.NO_WRAP)))
        } catch (e: GeneralSecurityException) {
            Log.w("JetStream", "stored API key could not be decrypted; it must be entered again")
            null
        }
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply { init(spec) }.generateKey()
    }

    private fun b64(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)

    private companion object {
        fun slot(provider: Provider) = when (provider) {
            Provider.ANTHROPIC -> "anthropic_api_key"
            Provider.OPENROUTER -> "openrouter_api_key"
        }

        const val KEY_ALIAS = "jetstream_api_key"
        const val KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
