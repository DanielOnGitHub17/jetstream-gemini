package dev.jetstream.app.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import dev.jetstream.app.JetStreamApp
import dev.jetstream.app.agent.SelfTest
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
 * With `--ez demo true` it runs the scripted demo.
 */
class SelfTestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val runtime = (context.applicationContext as JetStreamApp).runtime
        intent.getStringExtra("say")?.let { request ->
            Log.i(TAG, "debug request: $request")
            runtime.submit(request)
            return
        }
        if (intent.getBooleanExtra("demo", false)) {
            Log.i(TAG, "debug demo started=${runtime.runDemo()}")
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

    private companion object {
        const val TAG = "JetStream"
        const val SCRIPT_FILE = "selftest-script.json"
    }
}
