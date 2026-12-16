package dev.jetstream.core.agent

import com.fasterxml.jackson.databind.ObjectMapper
import dev.jetstream.core.screen.Size
import dev.jetstream.core.tools.ImagePoint
import dev.jetstream.core.tools.ToolCall
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Base64

/** What has to be true of the screen before a saved step may run again. */
sealed interface Expected {
    /** The step brings up its own starting point: opening an app or a page, going home, starting a timer. */
    data object Anything : Expected

    /**
     * The step finds its control by label and reads its state before touching it, so the rest of the
     * page may differ. [control] is a digest of the label that was found, null when none is needed.
     */
    data class InApp(val app: String, val control: String?) : Expected

    /**
     * The step acts on what is in front of it. [print] is a digest of the app, the display size and
     * every element with its state; [elements] is how many there were, for the log. [patch] is set
     * when the step touches bare coordinates.
     */
    data class Screen(val print: String, val elements: Int, val patch: Patch?) : Expected
}

/** One action that worked, as the model asked for it, and the screen it was asked for. */
data class SavedStep(val call: ToolCall, val expected: Expected)

/**
 * [app] is what was in front when the request was made, because the same words can mean something
 * else in another app. [strict] is true when the model had been told to ask before sending or paying.
 * [end] is the screen the run finished on, or null when every closing action confirmed its own result.
 * [proven] is false when the run changed less than was asked for, so that the model has to check the
 * result: it may have found things already as the user wanted them, which need not be so the next time.
 */
data class SavedRun(
    val request: String, val app: String?, val strict: Boolean,
    val steps: List<SavedStep>, val end: Expected.Screen?, val proven: Boolean,
)

/**
 * The runs that can be repeated without the model, by request. It holds text the user typed or said
 * and the labels of what was tapped, so [persist] must keep it on the device and out of backups.
 */
class Shortcuts(saved: String? = null, private val persist: (String?) -> Unit = {}) {
    private val runs = LinkedHashMap<Pair<String, String?>, SavedRun>()
    private val size: MutableStateFlow<Int>

    init {
        saved?.let(ShortcutJson::read)?.forEach { runs[it.request to it.app] = it }
        size = MutableStateFlow(runs.size)
    }

    val count: StateFlow<Int> get() = size

    /** The run saved for [request] made from [app]. With [strict] on, one that was learned without it does not count. */
    fun find(request: String, app: String?, strict: Boolean): SavedRun? =
        runs[LocalCommands.plain(request) to app]?.takeIf { it.strict || !strict }

    fun save(run: SavedRun) {
        val plain = run.copy(request = LocalCommands.plain(run.request))
        val key = plain.request to plain.app
        runs.remove(key)
        runs[key] = plain
        while (runs.size > MAX_RUNS) runs.remove(runs.keys.first())
        changed()
    }

    /** Forgets [request] in every app it was made from. True when there was one to forget. */
    fun forget(request: String): Boolean {
        val plain = LocalCommands.plain(request)
        return runs.keys.removeAll { it.first == plain }.also { if (it) changed() }
    }

    fun clear() {
        runs.clear()
        changed()
    }

    private fun changed() {
        size.value = runs.size
        persist(if (runs.isEmpty()) null else ShortcutJson.write(runs.values))
    }

    private companion object {
        const val MAX_RUNS = 30
    }
}

/** Stored text that does not read back exactly, or comes from another version, counts as no shortcuts. */
private object ShortcutJson {
    private const val VERSION = 1
    private val json = ObjectMapper()

    fun write(runs: Collection<SavedRun>): String = json.writeValueAsString(
        mapOf("version" to VERSION, "runs" to runs.map { run ->
            mapOf(
                "request" to run.request,
                "app" to run.app,
                "strict" to run.strict,
                "steps" to run.steps.map {
                    mapOf("tool" to it.call.name, "input" to it.call.input, "expected" to expected(it.expected))
                },
                "end" to run.end?.let(::expected),
                "proven" to run.proven,
            )
        })
    )

    fun read(text: String): List<SavedRun> = try {
        val root = json.readValue(text, Map::class.java)
        if (root["version"] != VERSION) emptyList()
        else maps(root["runs"]).map { run ->
            SavedRun(
                run["request"] as String,
                run["app"] as String?,
                run["strict"] as Boolean,
                maps(run["steps"]).mapIndexed { i, step ->
                    SavedStep(ToolCall("saved-$i", step["tool"] as String, map(step["input"])), expected(map(step["expected"])))
                },
                run["end"]?.let { expected(map(it)) as Expected.Screen },
                run["proven"] as Boolean,
            )
        }
    } catch (_: Exception) {
        emptyList()
    }

    private fun expected(e: Expected): Map<String, Any?> = when (e) {
        Expected.Anything -> mapOf("kind" to "anything")
        is Expected.InApp -> mapOf("kind" to "in_app", "app" to e.app, "control" to e.control)
        is Expected.Screen -> mapOf("kind" to "screen", "print" to e.print, "elements" to e.elements, "patch" to e.patch?.let(::patch))
    }

    private fun expected(m: Map<String, Any?>): Expected = when (m["kind"]) {
        "anything" -> Expected.Anything
        "in_app" -> Expected.InApp(m["app"] as String, m["control"] as String?)
        "screen" -> Expected.Screen(m["print"] as String, m["elements"] as Int, m["patch"]?.let { patch(map(it)) })
        else -> throw IllegalArgumentException("unknown kind")
    }

    private fun patch(p: Patch) = mapOf(
        "width" to p.image.width, "height" to p.image.height, "x" to p.at.x, "y" to p.at.y,
        "cells" to Base64.getEncoder().encodeToString(p.cells),
    )

    private fun patch(m: Map<String, Any?>) = Patch(
        Size(m["width"] as Int, m["height"] as Int),
        ImagePoint((m["x"] as Number).toDouble(), (m["y"] as Number).toDouble()),
        Base64.getDecoder().decode(m["cells"] as String),
    )

    private fun map(value: Any?): Map<String, Any?> = (value as Map<*, *>).entries.associate { (k, v) -> k as String to v }

    private fun maps(value: Any?): List<Map<String, Any?>> = (value as List<*>).map(::map)
}
