package dev.jetstream.app.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import dev.jetstream.app.JetStreamApp
import dev.jetstream.app.agent.DemoScenario
import dev.jetstream.app.agent.SelfTest
import dev.jetstream.app.settings.Engine
import dev.jetstream.core.agent.Provider
import dev.jetstream.app.service.JetStreamAccessibilityService
import dev.jetstream.core.agent.ElementFormatter
import dev.jetstream.core.screen.CoordinateMapper
import dev.jetstream.core.screen.ScreenshotSizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import dev.jetstream.core.agent.ModelTurn
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Starts the device self-test. With `--ez custom true` it runs the tool calls in
 * `selftest-script.json` from the app's external files directory instead of the built-in script:
 * a JSON array of `{"name": "tap", "input": {"x": 10, "y": 20}}` objects, one model turn each.
 * With `--es say "some request"` it sends that request to the selected engine instead, as if typed.
 * With `--ez demo true` it runs the plan demo; `--es scenario search` picks the search demo, and
 * `--ez voice false` leaves out the plan demo's own simulated interruption so one can be sent by hand.
 * With `--es speak "don't change that one"` it plays that sentence through the speech path, as if the
 * microphone had heard it; `--ei speak_ms 1500` sets how long the speaking lasts.
 * With `--ez dump true` it logs the element list the agent would be given for the current screen.
 * With `--ez import_key true` it saves the API key found in `api-key.txt` in that directory, deletes
 * the file and selects the Claude engine; add `--es provider openrouter` for an OpenRouter key.
 * The key is never logged.
 */
class SelfTestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val runtime = (context.applicationContext as JetStreamApp).runtime
        if (intent.getBooleanExtra("import_key", false)) {
            val provider = if (intent.getStringExtra("provider") == "openrouter") Provider.OPENROUTER else Provider.ANTHROPIC
            importKey(context, provider)
            return
        }
        intent.getStringExtra("speak")?.let { utterance ->
            runtime.simulateSpeech(utterance, intent.getIntExtra("speak_ms", 600).toLong())
            return
        }
        if (intent.getBooleanExtra("dump", false)) {
            dump()
            return
        }
        intent.getStringExtra("say")?.let { request ->
            Log.i(TAG, "debug request: $request")
            runtime.submit(request)
            return
        }
        if (intent.getBooleanExtra("demo", false)) {
            val scenario = if (intent.getStringExtra("scenario") == "search") DemoScenario.SEARCH else DemoScenario.PLAN
            Log.i(TAG, "debug demo $scenario started=${runtime.runDemo(scenario, intent.getBooleanExtra("voice", true))}")
            return
        }
        if (!intent.getBooleanExtra("custom", false)) {
            SelfTest.run(runtime)
            return
        }
        val script = try {
            parse(File(context.getExternalFilesDir(null), SCRIPT_FILE).readText())
        } catch (e: IOException) {
            Log.e(TAG, "SELFTEST could not read $SCRIPT_FILE", e)
            return
        } catch (e: JSONException) {
            Log.e(TAG, "SELFTEST $SCRIPT_FILE is not valid", e)
            return
        }
        SelfTest.run(runtime, script)
    }

    private fun dump() {
        val device = JetStreamAccessibilityService.connected.value ?: return
        CoroutineScope(Dispatchers.Main).launch {
            val display = device.displaySize()
            val mapper = CoordinateMapper(ScreenshotSizer.targetSize(display, ScreenshotSizer.DEFAULT_LONG_EDGE), display)
            Log.i(TAG, "DUMP foreground ${device.currentPackage()}")
            ElementFormatter.format(device.uiTree(), mapper, 120).lineSequence().forEach { Log.i(TAG, "DUMP $it") }
        }
    }

    private fun parse(text: String): List<ModelTurn> {
        val calls = JSONArray(text)
        return (0 until calls.length()).map { i ->
            val call = calls.getJSONObject(i)
            SelfTest.step(call.getString("name"), toMap(call.optJSONObject("input") ?: JSONObject()))
        } + SelfTest.finished
    }

    private fun toMap(json: JSONObject): Map<String, Any?> =
        json.keys().asSequence().associateWith { key -> plain(json.get(key)) }

    private fun plain(value: Any?): Any? = when (value) {
        is JSONObject -> toMap(value)
        is JSONArray -> (0 until value.length()).map { plain(value.get(it)) }
        JSONObject.NULL -> null
        else -> value
    }

    private fun importKey(context: Context, provider: Provider) {
        val file = File(context.getExternalFilesDir(null), KEY_FILE)
        val key = try {
            file.readText().trim()
        } catch (e: IOException) {
            Log.w(TAG, "no key file to import")
            return
        } finally {
            file.delete()
        }
        if (key.isEmpty()) {
            Log.w(TAG, "the key file was empty")
            return
        }
        val settings = (context.applicationContext as JetStreamApp).settings
        settings.update { it.copy(engine = Engine.CLAUDE, provider = provider) }
        settings.setApiKey(key, provider)
        Log.i(TAG, "${provider.label} API key imported, Claude engine selected")
    }

    private companion object {
        const val TAG = "JetStream"
        const val SCRIPT_FILE = "selftest-script.json"
        const val KEY_FILE = "api-key.txt"
    }
}
