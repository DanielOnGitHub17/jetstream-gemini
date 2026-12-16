package dev.jetstream.core.device

import dev.jetstream.core.gesture.Bounds
import dev.jetstream.core.gesture.Gesture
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

enum class GlobalAction { BACK, HOME, RECENTS, NOTIFICATIONS, QUICK_SETTINGS }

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

    /**
     * Returns once the screen has stopped changing for [quietMs], or after [maxMs] at the latest.
     * A controller that cannot tell waits the whole of [maxMs].
     */
    suspend fun awaitIdle(quietMs: Long, maxMs: Long) = delay(maxMs)
}
