package dev.jetstream.app.service

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.view.Display
import dev.jetstream.core.device.Screenshot
import dev.jetstream.core.screen.Size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.coroutines.resume

class ScreenCapture(private val service: AccessibilityService) {

    suspend fun capture(target: Size, jpegQuality: Int): Screenshot {
        var failure = 0
        repeat(ATTEMPTS) { attempt ->
            when (val result = takeOnce()) {
                is Result.Ok -> return encode(result.bitmap, target, jpegQuality)
                is Result.Failed -> {
                    failure = result.code
                    // The system rate-limits screenshots; a short pause clears it.
                    delay(RETRY_DELAY_MS * (attempt + 1))
                }
            }
        }
        throw IOException("screenshot failed with code $failure")
    }

    private sealed interface Result {
        class Ok(val bitmap: Bitmap) : Result
        class Failed(val code: Int) : Result
    }

    private suspend fun takeOnce(): Result = suspendCancellableCoroutine { continuation ->
        service.takeScreenshot(
            Display.DEFAULT_DISPLAY,
            service.mainExecutor,
            object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                    val buffer = screenshot.hardwareBuffer
                    val bitmap = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                        ?.copy(Bitmap.Config.ARGB_8888, false)
                    buffer.close()
                    if (continuation.isActive) {
                        continuation.resume(if (bitmap != null) Result.Ok(bitmap) else Result.Failed(-1))
                    }
                }

                override fun onFailure(errorCode: Int) {
                    if (continuation.isActive) continuation.resume(Result.Failed(errorCode))
                }
            },
        )
    }

    private suspend fun encode(full: Bitmap, target: Size, quality: Int): Screenshot = withContext(Dispatchers.Default) {
        val display = Size(full.width, full.height)
        // The requested size was computed from window metrics; if the capture's orientation
        // disagrees, keep the capture's aspect ratio rather than stretching it.
        val size = if ((target.width >= target.height) == (display.width >= display.height)) target
        else Size(target.height, target.width)
        val scaled = if (size == display) full else Bitmap.createScaledBitmap(full, size.width, size.height, true)
        val bytes = ByteArrayOutputStream().use { stream ->
            scaled.compress(Bitmap.CompressFormat.JPEG, quality, stream)
            stream.toByteArray()
        }
        if (scaled !== full) scaled.recycle()
        full.recycle()
        Screenshot(bytes, size, display)
    }

    private companion object {
        const val ATTEMPTS = 4
        const val RETRY_DELAY_MS = 400L
    }
}
