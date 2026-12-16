package dev.jetstream.core.device

import dev.jetstream.core.gesture.Bounds
import dev.jetstream.core.gesture.Gesture
import dev.jetstream.core.screen.Size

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
)

data class AppInfo(val label: String, val packageName: String)

enum class GlobalAction { BACK, HOME, RECENTS, NOTIFICATIONS, QUICK_SETTINGS }

enum class SetTextResult { OK, NO_FOCUSED_FIELD, PASSWORD_FIELD, FAILED }

/** Everything the agent can do to, or learn about, the device. All coordinates are display pixels. */
interface DeviceController {
    suspend fun displaySize(): Size

    /** A JPEG of the current screen, downscaled to exactly [target]. */
    suspend fun screenshot(target: Size, jpegQuality: Int): Screenshot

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
}
