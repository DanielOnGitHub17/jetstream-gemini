package dev.jetstream.app.service

import android.app.NotificationManager
import android.app.SearchManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.provider.CalendarContract
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import dev.jetstream.core.device.DirectResult
import dev.jetstream.core.device.IntentKind
import dev.jetstream.core.device.IntentRequest
import dev.jetstream.core.device.MediaKey
import dev.jetstream.core.device.SystemSetting
import kotlin.math.roundToInt

/** The things Android lets an ordinary app do outright, so the agent need not work through a screen for them. */
class DirectControls(private val context: Context) {
    private val notifications get() = context.getSystemService(NotificationManager::class.java)
    private val audio get() = context.getSystemService(AudioManager::class.java)

    val canSetDoNotDisturb: Boolean get() = notifications.isNotificationPolicyAccessGranted
    val canWriteSettings: Boolean get() = Settings.System.canWrite(context)

    fun set(setting: SystemSetting, value: Int): DirectResult = try {
        when (setting) {
            SystemSetting.DO_NOT_DISTURB -> doNotDisturb(value > 0)
            SystemSetting.FLASHLIGHT -> flashlight(value > 0)
            SystemSetting.BRIGHTNESS -> brightness(value)
            SystemSetting.MEDIA_VOLUME -> volume(setting, AudioManager.STREAM_MUSIC, value)
            SystemSetting.RING_VOLUME -> volume(setting, AudioManager.STREAM_RING, value)
            SystemSetting.ALARM_VOLUME -> volume(setting, AudioManager.STREAM_ALARM, value)
        }
    } catch (e: SecurityException) {
        // Changing the ringer while Do Not Disturb is on is one way to land here.
        DirectResult(false, "Android did not allow ${setting.title} to be changed directly right now.")
    }

    private fun doNotDisturb(on: Boolean): DirectResult {
        if (!canSetDoNotDisturb) {
            return DirectResult(false, "JetStream has not been given Do Not Disturb access; JetStream's settings offer it.")
        }
        notifications.setInterruptionFilter(
            if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL
        )
        val nowOn = notifications.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
        return if (nowOn == on) DirectResult(true, "Do Not Disturb is now ${if (on) "on" else "off"}.")
        // Another mode or schedule can keep it on; that one is not JetStream's to end.
        else DirectResult(false, "Do Not Disturb is still ${if (nowOn) "on" else "off"} after asking; something else is holding it.")
    }

    private fun flashlight(on: Boolean): DirectResult {
        val cameras = context.getSystemService(CameraManager::class.java)
        val withFlash = cameras.cameraIdList.firstOrNull {
            cameras.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return DirectResult(false, "This device has no flashlight.")
        return try {
            cameras.setTorchMode(withFlash, on)
            DirectResult(true, "The flashlight is now ${if (on) "on" else "off"}.")
        } catch (e: CameraAccessException) {
            DirectResult(false, "The camera is in use, so the flashlight could not be changed.")
        }
    }

    private fun brightness(percent: Int): DirectResult {
        if (!canWriteSettings) {
            return DirectResult(false, "JetStream has not been allowed to change system settings; JetStream's settings offer it.")
        }
        val resolver = context.contentResolver
        // A level set by hand is overruled at once while adaptive brightness is on.
        Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, (percent * 255 / 100).coerceIn(1, 255))
        return DirectResult(true, "Screen brightness is now $percent percent, and adaptive brightness is off.")
    }

    private fun volume(setting: SystemSetting, stream: Int, percent: Int): DirectResult {
        val max = audio.getStreamMaxVolume(stream)
        audio.setStreamVolume(stream, (max * percent / 100.0).roundToInt(), 0)
        val now = (audio.getStreamVolume(stream) * 100.0 / max).roundToInt()
        return DirectResult(true, "${setting.title} is now $now percent.")
    }

    fun mediaKey(key: MediaKey): Boolean {
        val code = when (key) {
            MediaKey.PLAY_PAUSE -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            MediaKey.NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
            MediaKey.PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        }
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        return true
    }

    fun setClipboard(text: String): Boolean = try {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("JetStream", text))
        true
    } catch (e: RuntimeException) {
        Log.w(TAG, "clipboard refused", e)
        false
    }

    fun intent(request: IntentRequest): Intent {
        val intent = when (request.kind) {
            IntentKind.VIEW -> Intent(Intent.ACTION_VIEW, Uri.parse(request.data))
            IntentKind.WEB_SEARCH -> Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, request.text)
            IntentKind.SHARE_TEXT -> Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, request.text)
            IntentKind.NEW_CALENDAR_EVENT ->
                Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI).putExtra(CalendarContract.Events.TITLE, request.text)
        }
        request.extras.forEach { (name, value) ->
            // Calendar times are numbers; everything else travels as text.
            if (name in LONG_EXTRAS && value.toLongOrNull() != null) intent.putExtra(name, value.toLong()) else intent.putExtra(name, value)
        }
        if (request.packageName.isNotEmpty()) intent.setPackage(request.packageName)
        return if (request.kind == IntentKind.SHARE_TEXT && request.packageName.isEmpty()) Intent.createChooser(intent, null) else intent
    }

    private companion object {
        const val TAG = "JetStream"
        val LONG_EXTRAS = setOf(CalendarContract.EXTRA_EVENT_BEGIN_TIME, CalendarContract.EXTRA_EVENT_END_TIME)
    }
}
