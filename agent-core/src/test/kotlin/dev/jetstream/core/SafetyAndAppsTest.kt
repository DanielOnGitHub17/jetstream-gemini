package dev.jetstream.core

import dev.jetstream.core.agent.ElementFormatter
import dev.jetstream.core.device.AppInfo
import dev.jetstream.core.device.AppMatcher
import dev.jetstream.core.device.UiElement
import dev.jetstream.core.gesture.Bounds
import dev.jetstream.core.safety.SafetyPolicy
import dev.jetstream.core.screen.CoordinateMapper
import dev.jetstream.core.screen.Size
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SafetyAndAppsTest {
    @Test
    fun `default policy blocks finance, wallet, password and authenticator apps`() {
        val policy = SafetyPolicy()
        listOf(
            "com.chase.sig.android.bank",
            "com.example.MyBank",
            "com.google.android.apps.walletnfcrel",
            "com.paypal.android.p2pmobile",
            "com.venmo",
            "com.squareup.cash",
            "com.google.android.apps.authenticator2",
            "com.azure.authenticator",
            "com.authy.authy",
            "com.x8bit.bitwarden",
            "com.agilebits.onepassword",
            "com.samsung.android.spay",
        ).forEach { assertTrue(policy.isBlocked(it), it) }
    }

    @Test
    fun `ordinary apps and unknown foreground are not blocked`() {
        val policy = SafetyPolicy()
        listOf("com.android.settings", "com.google.android.youtube", "com.android.chrome", "com.whatsapp")
            .forEach { assertFalse(policy.isBlocked(it), it) }
        assertFalse(policy.isBlocked(null))
    }

    @Test
    fun `custom patterns are globs and replace the defaults`() {
        val policy = SafetyPolicy(SafetyPolicy.parse("com.acme.*\n  org.Secret , \n"))
        assertEquals(listOf("com.acme.*", "org.Secret"), policy.patterns)
        assertTrue(policy.isBlocked("com.acme.notes"))
        assertTrue(policy.isBlocked("ORG.secret"))
        assertFalse(policy.isBlocked("com.acmefoo"))
        assertFalse(policy.isBlocked("com.example.bank"))
        assertFalse(SafetyPolicy(emptyList()).isBlocked("com.example.bank"))
    }

    private val apps = listOf(
        AppInfo("Settings", "com.android.settings"),
        AppInfo("YouTube", "com.google.android.youtube"),
        AppInfo("YouTube Music", "com.google.android.apps.youtube.music"),
        AppInfo("Google Maps", "com.google.android.apps.maps"),
        AppInfo("Clock", "com.google.android.deskclock"),
    )

    @Test
    fun `app names match exactly, by word, by prefix and with typos`() {
        assertEquals("com.android.settings", AppMatcher.best("settings", apps)?.packageName)
        assertEquals("com.google.android.youtube", AppMatcher.best("YouTube", apps)?.packageName)
        assertEquals("com.google.android.apps.youtube.music", AppMatcher.best("youtube music", apps)?.packageName)
        assertEquals("com.google.android.apps.maps", AppMatcher.best("maps", apps)?.packageName)
        assertEquals("com.android.settings", AppMatcher.best("setings", apps)?.packageName)
        assertEquals("com.google.android.deskclock", AppMatcher.best("the clock app", apps)?.packageName)
        assertEquals("com.google.android.deskclock", AppMatcher.best("com.google.android.deskclock", apps)?.packageName)
    }

    @Test
    fun `unrelated names match nothing`() {
        assertNull(AppMatcher.best("spreadsheet", apps))
        assertNull(AppMatcher.best("", apps))
        assertNull(AppMatcher.best("s", apps))
    }

    @Test
    fun `elements are listed with screenshot-pixel centres and flags, passwords masked`() {
        val mapper = CoordinateMapper(Size(1344, 840), Size(2560, 1600))
        val text = ElementFormatter.format(
            listOf(
                UiElement("button", "Network &\n internet", Bounds(0f, 0f, 2560f, 200f), clickable = true),
                UiElement("input", "hunter2", Bounds(100f, 400f, 500f, 500f), editable = true, password = true, focused = true),
                UiElement("text", "", Bounds(0f, 0f, 10f, 10f)),
                UiElement("switch", "Wi-Fi", Bounds(2000f, 600f, 2200f, 700f), clickable = true, checkable = true, checked = true),
                UiElement("button", "Off screen", Bounds(3000f, 0f, 3100f, 100f), clickable = true),
            ),
            mapper,
            max = 60,
        )
        assertEquals(
            """
            <screen_elements>
            button "Network & internet" @ (672,53) [clickable]
            input @ (158,236) [editable,password,focused]
            switch "Wi-Fi" @ (1103,341) [clickable,checked]
            </screen_elements>
            """.trimIndent(),
            text,
        )
    }

    @Test
    fun `element list is capped`() {
        val mapper = CoordinateMapper(Size(100, 100), Size(100, 100))
        val many = List(200) { UiElement("text", "item $it", Bounds(0f, it / 4f, 50f, it / 4f + 1f)) }
        assertEquals(12, ElementFormatter.format(many, mapper, max = 10).lines().size)
    }
}
