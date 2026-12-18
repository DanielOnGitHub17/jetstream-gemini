package dev.jetstream.core.device

import dev.jetstream.core.gesture.Bounds
import dev.jetstream.core.gesture.Gesture
import dev.jetstream.core.gesture.Point
import dev.jetstream.core.screen.Size
import kotlinx.coroutines.delay

class Screenshot(val jpeg: ByteArray, val imageSize: Size, val displaySize: Size)

data class UiElement(
    val role: String,
    val text: String,
    /** Bounds in real display pixels. */
    val bounds: Bounds,
    val clickable: Boolean = false,
    val editable: Boolean = false,
    val password: Boolean = false,
    val scrollable: Boolean = false,
    val checkable: Boolean = false,
    val checked: Boolean = false,
    val focused: Boolean = false,
    val enabled: Boolean = true,
    /** State the app describes in words, such as "On" for a tile or "Selected" for a tab. */
    val state: String = "",
    /** True in the window the user is working in, false in the status bar, the keyboard and what lies behind. */
    val inUse: Boolean = true,
)

/** A rectangle of screenshot pixels. */
data class PixelArea(val left: Int, val top: Int, val width: Int, val height: Int)

data class AppInfo(val label: String, val packageName: String)

/** Things the device can be told to do outright, with no screen to work through. Switches take 0 or 100. */
enum class SystemSetting(val wire: String, val title: String, val isSwitch: Boolean) {
    DO_NOT_DISTURB("do_not_disturb", "Do Not Disturb", true),
    FLASHLIGHT("flashlight", "The flashlight", true),
    BRIGHTNESS("brightness", "Screen brightness", false),
    MEDIA_VOLUME("media_volume", "Media volume", false),
    RING_VOLUME("ring_volume", "Ring volume", false),
    ALARM_VOLUME("alarm_volume", "Alarm volume", false);

    companion object {
        fun of(wire: String): SystemSetting? = entries.firstOrNull { it.wire == wire }
    }
}

/** How a direct command ended: [state] is what the device reports afterwards, or why it could not be done. */
data class DirectResult(val ok: Boolean, val state: String)

enum class MediaKey { PLAY_PAUSE, NEXT, PREVIOUS }

enum class IntentKind { VIEW, WEB_SEARCH, SHARE_TEXT, NEW_CALENDAR_EVENT }

/** A request to another app, built from a short list of kinds that only open something for the user to finish. */
data class IntentRequest(
    val kind: IntentKind,
    val data: String = "",
    val text: String = "",
    val packageName: String = "",
    val extras: Map<String, String> = emptyMap(),
)

enum class GlobalAction { BACK, HOME, RECENTS, NOTIFICATIONS, QUICK_SETTINGS, DPAD_UP, DPAD_DOWN, DPAD_LEFT, DPAD_RIGHT, DPAD_CENTER }

/** Ways to press a control other than touching the glass, each one an action the accessibility framework offers on the control itself. */
enum class NodeAction(val described: String) {
    CLICK("an accessibility click"),
    FOCUS_AND_CLICK("focus, then an accessibility click"),
    SELECT("an accessibility select"),
    EXPAND("an accessibility expand"),
    KEY_CENTER("input focus, then the centre key"),
    LONG_CLICK("an accessibility long click"),
}

enum class SetTextResult { OK, NO_FOCUSED_FIELD, PASSWORD_FIELD, FAILED }

/** Everything the agent can do to, or learn about, the device. All coordinates are display pixels. */
interface DeviceController {
    suspend fun displaySize(): Size

    /** A JPEG of the current screen, downscaled to exactly [target]. */
    suspend fun screenshot(target: Size, jpegQuality: Int): Screenshot

    /** The colours in [area] of [shot], row by row as ARGB. Null when this controller cannot read them back. */
    suspend fun pixels(shot: Screenshot, area: PixelArea): IntArray? = null

    suspend fun uiTree(): List<UiElement>

    suspend fun dispatch(gesture: Gesture): Boolean

    /**
     * Performs [action] on the control under [at], or on the nearest one around it that takes the action.
     * False when nothing there takes it, or the app refused.
     */
    suspend fun actAt(at: Point, action: NodeAction): Boolean = false

    /** Grows by one for each change the system reports in another app's windows. Negative when this controller cannot tell. */
    fun screenChanges(): Long = -1

    /** Shows the user [text] and, when known, the spot to tap; null [text] takes it away. */
    suspend fun showHandOff(text: String?, spot: Bounds?) = Unit

    suspend fun setText(text: String, replace: Boolean): SetTextResult

    /** Presses the keyboard's action key (enter / search / send) on the focused field. */
    suspend fun imeEnter(): Boolean

    suspend fun globalAction(action: GlobalAction): Boolean

    suspend fun launchableApps(): List<AppInfo>

    suspend fun openApp(packageName: String): Boolean

    /** Package of the app in the foreground, or null when unknown. */
    suspend fun currentPackage(): String?

    /** Starts the settings screen that answers the intent action [action]. False when nothing does. */
    suspend fun openSettings(action: String): Boolean = false

    /** Asks the clock app to start a countdown without showing its own screen. False when no app takes it. */
    suspend fun setTimer(seconds: Int, label: String): Boolean = false

    /** Asks the clock app to set an alarm for the next [hour]:[minute], 24-hour. False when no app takes it. */
    suspend fun setAlarm(hour: Int, minute: Int, label: String): Boolean = false

    /** Opens a link in whichever app handles it. False when none does. */
    suspend fun openUrl(url: String): Boolean = false

    /** Changes [setting] without going through a screen. [value] is 0 to 100; a switch is off at 0 and on otherwise. */
    suspend fun setSystem(setting: SystemSetting, value: Int): DirectResult =
        DirectResult(false, "It cannot be changed directly on this device.")

    suspend fun mediaKey(key: MediaKey): Boolean = false

    suspend fun startIntent(request: IntentRequest): Boolean = false

    suspend fun setClipboard(text: String): Boolean = false

    /**
     * Returns once the screen has stopped changing for [quietMs], or after [maxMs] at the latest.
     * A controller that cannot tell waits the whole of [maxMs].
     */
    suspend fun awaitIdle(quietMs: Long, maxMs: Long) = delay(maxMs)
}
