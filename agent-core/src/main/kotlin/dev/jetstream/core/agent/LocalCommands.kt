package dev.jetstream.core.agent

import dev.jetstream.core.device.AppMatcher
import dev.jetstream.core.device.DeviceController
import dev.jetstream.core.device.SettingsPage
import dev.jetstream.core.device.SystemSetting
import dev.jetstream.core.safety.RiskGate
import dev.jetstream.core.safety.RiskyTarget
import dev.jetstream.core.safety.SafetyPolicy
import dev.jetstream.core.tools.AgentAction
import dev.jetstream.core.tools.Key
import kotlinx.coroutines.delay

/**
 * Requests simple enough to carry out without asking the model: opening an app by its exact name,
 * home, back, and the handful of system switches everyone asks for. Anything else, and anything
 * that does not go exactly to plan here, is left for the model, so a wrong guess costs a moment
 * and never a wrong action.
 */
class LocalCommands(
    private val device: DeviceController,
    private val policy: SafetyPolicy = SafetyPolicy(),
    riskGate: RiskGate? = null,
    confirm: suspend (RiskyTarget) -> Boolean = { false },
) {
    private val executor = ToolExecutor(device, policy, askUser = { null }, riskGate, confirm = confirm)

    /** What to tell the user once it is done, or null when the model should take the request instead. */
    suspend fun run(request: String): String? = when (val command = parse(request)) {
        null -> null
        Command.Home -> press(Key.HOME, "Home.")
        Command.Back -> press(Key.BACK, "Back.")
        is Command.Open -> open(command.name)
        is Command.Switch -> switch(command)
        is Command.Direct -> direct(command) ?: command.fallback?.let { switch(Command.Switch(it, command.on)) }
    }

    private suspend fun direct(command: Command.Direct): String? {
        val outcome = executor.execute(AgentAction.SetSystem(command.setting, if (command.on) 100 else 0), null)
        return outcome.message.takeIf { !outcome.isError }
    }

    private suspend fun press(key: Key, done: String): String? =
        done.takeIf { !executor.execute(AgentAction.PressKey(key), null).isError }

    private suspend fun open(name: String): String? {
        val wanted = AppMatcher.normalize(name)
        val app = device.launchableApps().singleOrNull { AppMatcher.normalize(it.label) == wanted } ?: return null
        if (policy.isBlocked(app.packageName)) return null
        return "Opened ${app.label}.".takeIf { !executor.execute(AgentAction.OpenApp(app.label), null).isError }
    }

    private suspend fun switch(command: Command.Switch): String? {
        if (executor.execute(AgentAction.OpenSettings(command.target.page), null).isError) return null
        var label: String? = null
        for (look in 0 until LOOKS) {
            val tree = device.uiTree()
            label = command.target.labels.firstOrNull { ScreenFinder.toggle(tree, it) != null }
            if (label != null) break
            delay(LOOK_AGAIN_MS)
        }
        val outcome = executor.execute(AgentAction.SetToggle(label ?: return null, command.on), null)
        return outcome.message.takeIf { !outcome.isError }?.removeSuffix(" Nothing was changed.")
    }

    sealed interface Command {
        data object Home : Command
        data object Back : Command
        data class Open(val name: String) : Command
        data class Switch(val target: Target, val on: Boolean) : Command

        /** A switch the device can be told to flip outright; [fallback] is its settings row, where it has one. */
        data class Direct(val setting: SystemSetting, val on: Boolean, val fallback: Target? = null) : Command
    }

    /** A system switch: what people call it, the settings page it lives on, and what its row may be labelled. */
    enum class Target(val names: List<String>, val page: SettingsPage, val labels: List<String>, val opposites: List<String> = emptyList()) {
        DARK_THEME(
            listOf("dark theme", "dark mode", "night mode", "night theme", "dark"), SettingsPage.DISPLAY, listOf("Dark theme", "Dark mode"),
            // Turning one of these on turns the switch off.
            opposites = listOf("light theme", "light mode", "day mode"),
        ),
        WIFI(listOf("wi-fi", "wifi", "wi fi", "wireless"), SettingsPage.WIFI, listOf("Use Wi-Fi", "Wi-Fi")),
        BLUETOOTH(listOf("bluetooth", "blue tooth"), SettingsPage.BLUETOOTH, listOf("Use Bluetooth", "Bluetooth")),
        AIRPLANE_MODE(
            listOf("airplane mode", "aeroplane mode", "flight mode", "plane mode", "airplane", "aeroplane"),
            SettingsPage.AIRPLANE_MODE, listOf("Airplane mode", "Flight mode"),
        ),
        LOCATION(listOf("location", "gps", "location services", "location service"), SettingsPage.LOCATION, listOf("Use location", "Location")),
        BATTERY_SAVER(
            listOf("battery saver", "power saving", "power saving mode", "battery saver mode", "power saver", "battery saving", "low power mode"),
            SettingsPage.BATTERY, listOf("Use Battery Saver", "Battery Saver", "Power saving"),
        ),
    }

    companion object {
        private val DIRECT = mapOf(
            SystemSetting.DO_NOT_DISTURB to listOf("do not disturb", "dnd", "do not disturb mode", "don't disturb", "dont disturb"),
            SystemSetting.FLASHLIGHT to listOf("flashlight", "torch", "flash light", "torchlight"),
        )
        private const val LOOKS = 8
        private const val LOOK_AGAIN_MS = 200L

        private val FILLER = Regex("^(?:(?:hey |ok |okay )?jetstream[, ]+|please |can you |could you )+|(?: please| for me| now)+$")
        private val HOME = Regex("(?:go |go to |go back |go back to |back to |return |return to |take me |show |show me )?(?:to )?(?:the )?home(?: screen| page)?")
        private val BACK = Regex("(?:go |press |tap |hit )?back(?: one| once| a screen| one screen)?|(?:go to )?(?:the )?previous (?:screen|page)")
        private val OPEN = Regex("(?:(?:open|launch|start)(?: up)?|bring up|pull up|fire up) (?:the |my )?(.+?)(?: app)?")
        private val SWITCHES = listOf(
            Regex("(?:turn|switch|put|flip) (on|off) (?:the |my )?(.+)") to (1 to 2),
            Regex("(?:turn|switch|put|flip|set) (?:the |my )?(.+?) (?:to )?(on|off)") to (2 to 1),
            Regex("(enable|disable|activate|deactivate) (?:the |my )?(.+)") to (1 to 2),
            Regex("(?:the |my )?(.+) (on|off)") to (2 to 1),
        )
        private val ON_WORDS = setOf("on", "enable", "activate")
        private val TRAILING_MODE = Regex(" (?:setting|option)$")

        /** The request in lower case without politeness, so "Please turn on dark theme." and "turn on dark theme" are one. */
        internal fun plain(request: String): String =
            request.lowercase().replace(Regex("\\s+"), " ").trim().trimEnd('.', '!', '?').replace(FILLER, "").trim()

        /** Only whole-sentence matches count: "open Settings and search for bluetooth" is not a request to open an app. */
        fun parse(request: String): Command? {
            val text = plain(request)
            if (text.isEmpty()) return null
            if (HOME.matches(text)) return Command.Home
            if (BACK.matches(text)) return Command.Back
            for ((pattern, groups) in SWITCHES) {
                val match = pattern.matchEntire(text) ?: continue
                val name = match.groupValues[groups.second].trim().replace(TRAILING_MODE, "")
                val on = match.groupValues[groups.first] in ON_WORDS
                DIRECT.entries.firstOrNull { name in it.value }?.let { return Command.Direct(it.key, on) }
                Target.entries.firstOrNull { name in it.names }?.let { return Command.Switch(it, on) }
                Target.entries.firstOrNull { name in it.opposites }?.let { return Command.Switch(it, !on) }
            }
            OPEN.matchEntire(text)?.let { match ->
                val name = match.groupValues[1].trim()
                if (name.isNotEmpty() && " and " !in " $name " && " then " !in " $name ") return Command.Open(name)
            }
            return null
        }
    }
}
