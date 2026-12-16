package dev.jetstream.core

import dev.jetstream.core.device.AppInfo
import dev.jetstream.core.device.DeviceController
import dev.jetstream.core.device.GlobalAction
import dev.jetstream.core.device.Screenshot
import dev.jetstream.core.device.SetTextResult
import dev.jetstream.core.device.UiElement
import dev.jetstream.core.gesture.Gesture
import dev.jetstream.core.screen.Size

class FakeDeviceController(
    var display: Size = Size(2560, 1600),
    var foreground: String? = "com.android.launcher",
    var elements: List<UiElement> = emptyList(),
    var apps: List<AppInfo> = listOf(
        AppInfo("Settings", "com.android.settings"),
        AppInfo("YouTube", "com.google.android.youtube"),
        AppInfo("My Bank", "com.example.bank"),
    ),
) : DeviceController {
    val log = mutableListOf<String>()
    val gestures = mutableListOf<Gesture>()
    var screenshots = 0
    var setTextResult = SetTextResult.OK
    var onDispatch: suspend () -> Unit = {}
    var launchPolls = 0
    var launchesAs: String? = null
    private var launching: String? = null

    override suspend fun displaySize(): Size = display

    override suspend fun screenshot(target: Size, jpegQuality: Int): Screenshot {
        screenshots++
        return Screenshot(byteArrayOf(1, 2, 3), target, display)
    }

    override suspend fun uiTree(): List<UiElement> = elements

    override suspend fun dispatch(gesture: Gesture): Boolean {
        onDispatch()
        gestures += gesture
        log += "gesture"
        return true
    }

    override suspend fun setText(text: String, replace: Boolean): SetTextResult {
        log += "setText:$text:$replace"
        return setTextResult
    }

    override suspend fun imeEnter(): Boolean {
        log += "enter"
        return true
    }

    override suspend fun globalAction(action: GlobalAction): Boolean {
        log += "global:$action"
        return true
    }

    override suspend fun launchableApps(): List<AppInfo> = apps

    override suspend fun openApp(packageName: String): Boolean {
        log += "open:$packageName"
        if (launchPolls < 0) return true
        val shown = launchesAs ?: packageName
        if (launchPolls == 0) foreground = shown else launching = shown
        return true
    }

    var settingsPages = true
    var onSettings: (String) -> Unit = {}

    override suspend fun openSettings(action: String): Boolean {
        log += "settings:$action"
        if (settingsPages) onSettings(action)
        return settingsPages
    }

    var onIdle: suspend () -> Unit = {}

    override suspend fun awaitIdle(quietMs: Long, maxMs: Long) = onIdle()

    var clockApp = true

    override suspend fun setTimer(seconds: Int, label: String): Boolean {
        log += "timer:$seconds:$label"
        return clockApp
    }

    override suspend fun setAlarm(hour: Int, minute: Int, label: String): Boolean {
        log += "alarm:$hour:$minute:$label"
        return clockApp
    }

    /** Settings the fake may change directly; anything else answers as a device without the permission would. */
    val direct = mutableMapOf<dev.jetstream.core.device.SystemSetting, Int>()
    var directAllowed = true

    override suspend fun setSystem(setting: dev.jetstream.core.device.SystemSetting, value: Int): dev.jetstream.core.device.DirectResult {
        if (!directAllowed) return dev.jetstream.core.device.DirectResult(false, "JetStream has not been given access to ${setting.title}.")
        direct[setting] = value
        log += "system:${setting.wire}:$value"
        val state = if (setting.isSwitch) (if (value > 0) "on" else "off") else "$value percent"
        return dev.jetstream.core.device.DirectResult(true, "${setting.title} is now $state.")
    }

    override suspend fun mediaKey(key: dev.jetstream.core.device.MediaKey): Boolean {
        log += "media:${key.name}"
        return true
    }

    override suspend fun startIntent(request: dev.jetstream.core.device.IntentRequest): Boolean {
        log += "intent:${request.kind}:${request.data}:${request.text}:${request.packageName}"
        return true
    }

    override suspend fun setClipboard(text: String): Boolean {
        log += "clip:$text"
        return true
    }

    override suspend fun openUrl(url: String): Boolean {
        log += "url:$url"
        return true
    }

    override suspend fun currentPackage(): String? {
        if (launching != null && --launchPolls <= 0) {
            foreground = launching
            launching = null
        }
        return foreground
    }
}
