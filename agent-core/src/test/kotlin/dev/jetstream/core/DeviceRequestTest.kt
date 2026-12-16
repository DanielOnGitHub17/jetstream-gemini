package dev.jetstream.core

import dev.jetstream.core.attention.DeviceRequest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DeviceRequestTest {
    private val apps = listOf("Clock", "YouTube", "Chrome")

    @Test
    fun `an order that names a part of the device or an installed app is one, however politely it is put`() {
        listOf(
            "can you open the sound settings", "Take me to the battery page.", "show me the display settings please", "could you turn on the wifi",
            "I'd like to see my notifications", "could we go back to the settings", "please turn off bluetooth", "pull up the wifi settings",
            "let me see the storage page", "open up the settings for me", "can you scroll down a bit", "scroll down", "could you open the clock",
            "go ahead and open YouTube", "can you search the settings for hotspot", "okay, bring up the keyboard settings",
        ).forEach { assertTrue(DeviceRequest.isOne(it, apps), it) }
    }

    @Test
    fun `talk to someone else, about another device or another time, is not`() {
        listOf(
            "could you open the window, it's hot in here", "take me to the airport on Thursday", "show me what you bought", "open your book to page forty",
            "please turn off your mobile phones, the film is about to begin", "just open the app on your phone and show the man the code",
            "open the settings on yours and tell me what you see", "turn off the wifi when you leave", "she told me to open the settings",
            "to get started, open the settings menu and select your language", "first, open the camera app and point it at the code",
            "subscribe and turn on notifications so you never miss a video", "you should turn on dark mode on yours too", "turn it down, the baby is sleeping",
            "can you open it for me, my hands are full", "did you turn on the wifi", "maybe I should open the", "open the door", "could you open the spreadsheet",
            "I should really turn on dark mode at some point", "we should open the settings later", "show me", "",
        ).forEach { assertFalse(DeviceRequest.isOne(it, apps), it) }
    }

    @Test
    fun `an app counts only when it is installed`() {
        assertTrue(DeviceRequest.isOne("can you open Chrome", apps))
        assertFalse(DeviceRequest.isOne("can you open Chrome", emptyList()))
    }
}
