package dev.jetstream.core.attention

import dev.jetstream.core.agent.Triage
import dev.jetstream.core.device.AppMatcher

/**
 * Tells, without a model, a sentence that can only be an order to this device: "can you open the sound settings",
 * "take me to the battery page". It has to start as an order, name a part of the device or an installed app, and say
 * nothing that points at another person, another device or another time. Anything less certain is left to the judge,
 * since starting on side talk is the costly mistake. English only.
 */
object DeviceRequest {
    fun isOne(said: String, apps: List<String> = emptyList()): Boolean {
        var text = Triage.words(said)
        while (true) text = LEAD.firstOrNull { text.startsWith("$it ") }?.let { text.removePrefix("$it ") } ?: break
        while (true) text = TAIL.firstOrNull { text.endsWith(" $it") }?.let { text.removeSuffix(" $it") } ?: break
        if (text in BARE) return true
        val words = text.split(' ')
        if (words.size > MAX_WORDS || words.any { it in ELSEWHERE }) return false
        val rest = VERBS.firstOrNull { text.startsWith("$it ") }?.let { text.removePrefix("$it ") } ?: return false
        val padded = " $rest "
        if (PARTS.any { " $it " in padded }) return true
        val named = AppMatcher.normalize(rest.removePrefix("the ").removePrefix("my "))
        return apps.any { AppMatcher.normalize(it) == named }
    }

    private const val MAX_WORDS = 9

    /** Ways to begin an order politely, which change nothing about whom it is for once the rest names the device. */
    private val LEAD = listOf(
        "please", "okay", "ok", "can you", "could you", "would you", "will you", "can we", "could we", "let's", "let me", "go ahead and",
        "i want to", "i want you to", "i'd like to", "i would like to", "i'd like you to", "i need you to", "just",
    )
    private val TAIL = listOf("please", "for me", "a bit", "now", "again")

    private val VERBS = listOf(
        "open up", "open", "go back to", "go to", "take me to", "take me back to", "show me", "show", "see", "bring up", "pull up",
        "turn on", "turn off", "turn up", "turn down", "turn", "switch on", "switch off", "switch", "search", "mute", "lower", "raise",
        "increase", "decrease", "start", "close",
    )

    private val BARE = setOf("scroll down", "scroll up", "scroll left", "scroll right", "scroll down a page", "scroll up a page")

    /** Things that exist on this device and that nobody is asked to open, show or turn on anywhere else in a room. */
    private val PARTS = listOf(
        "settings", "setting", "wifi", "wi fi", "bluetooth", "brightness", "notifications", "notification", "home screen", "hotspot",
        "flashlight", "dark mode", "dark theme", "do not disturb", "airplane mode", "battery saver", "stopwatch", "screenshot",
        "battery page", "storage page", "display page", "bluetooth page", "sound page", "quick settings", "recent apps", "app drawer",
    )

    /** A word that points at someone else, something else or some other time, so the sentence is not an order for now. */
    private val ELSEWHERE = setOf(
        "your", "yours", "you", "his", "her", "hers", "him", "he", "she", "their", "theirs", "they", "them", "our", "ours", "we",
        "when", "if", "before", "after", "until", "unless", "while", "because", "then", "later", "tomorrow", "tonight", "yesterday",
        "should", "would", "could", "might", "said", "told", "asked", "did", "was", "were", "had",
    )
}
