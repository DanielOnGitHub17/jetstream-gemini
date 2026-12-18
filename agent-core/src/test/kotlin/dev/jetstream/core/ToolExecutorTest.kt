package dev.jetstream.core

import dev.jetstream.core.agent.ToolExecutor
import dev.jetstream.core.device.SetTextResult
import dev.jetstream.core.device.UiElement
import dev.jetstream.core.gesture.Bounds
import dev.jetstream.core.gesture.Point
import dev.jetstream.core.safety.SafetyPolicy
import dev.jetstream.core.screen.CoordinateMapper
import dev.jetstream.core.screen.Size
import dev.jetstream.core.tools.AgentAction
import dev.jetstream.core.tools.ImagePoint
import dev.jetstream.core.tools.Key
import dev.jetstream.core.tools.StrokeSpec
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ToolExecutorTest {
    private val device = FakeDeviceController()
    private val mapper = CoordinateMapper(Size(1344, 840), Size(2560, 1600))
    private var answer: String? = "yes"
    private val executor = ToolExecutor(device, SafetyPolicy(), askUser = { answer })

    @Test
    fun `tap is scaled from screenshot pixels to display pixels`() = runTest {
        val outcome = executor.execute(AgentAction.Tap(ImagePoint(672.0, 420.0)), mapper)
        assertFalse(outcome.isError)
        assertEquals(Point(1280f, 800f), device.gestures.single().strokes.single().points.single())
    }

    @Test
    fun `swipe, drag, pinch and multi touch build the expected strokes`() = runTest {
        executor.execute(AgentAction.Swipe(ImagePoint(0.0, 420.0), ImagePoint(672.0, 420.0), 300), mapper)
        executor.execute(AgentAction.Drag(ImagePoint(0.0, 0.0), ImagePoint(100.0, 100.0), 600), mapper)
        executor.execute(AgentAction.Pinch(ImagePoint(672.0, 420.0), 100.0, 400.0), mapper)
        executor.execute(
            AgentAction.MultiTouch(
                listOf(
                    StrokeSpec(listOf(ImagePoint(10.0, 10.0), ImagePoint(20.0, 20.0)), 0, 200),
                    StrokeSpec(listOf(ImagePoint(30.0, 30.0)), 50, 200),
                )
            ),
            mapper,
        )
        val (swipe, drag, pinch, multi) = device.gestures
        assertEquals(listOf(Point(0f, 800f), Point(1280f, 800f)), swipe.strokes.single().points)
        assertEquals(300, swipe.strokes.single().durationMs)
        assertEquals(600, drag.strokes.single().holdMs)
        assertEquals(2, pinch.strokes.size)
        assertEquals(2, multi.strokes.size)
        assertEquals(50, multi.strokes[1].startMs)
    }

    @Test
    fun `gestures without a screenshot are refused`() = runTest {
        assertTrue(executor.execute(AgentAction.Tap(ImagePoint(1.0, 1.0)), null).isError)
        assertTrue(device.gestures.isEmpty())
    }

    @Test
    fun `typing into a focused password field is refused before the device is touched`() = runTest {
        device.elements = listOf(
            UiElement("input", "", Bounds(0f, 0f, 10f, 10f), editable = true, password = true, focused = true)
        )
        val outcome = executor.execute(AgentAction.TypeText("hunter2", replace = true, submit = true), mapper)
        assertTrue(outcome.isError)
        assertTrue("password" in outcome.message)
        assertTrue(device.log.isEmpty())
    }

    @Test
    fun `a password field reported by the device is refused too`() = runTest {
        device.setTextResult = SetTextResult.PASSWORD_FIELD
        val outcome = executor.execute(AgentAction.TypeText("x", replace = false, submit = true), mapper)
        assertTrue(outcome.isError)
        assertFalse("enter" in device.log)
    }

    @Test
    fun `type text submits only after a successful set`() = runTest {
        assertEquals("Typed and submitted.", executor.execute(AgentAction.TypeText("cats", true, true), mapper).message)
        assertEquals(listOf("setText:cats:true", "enter"), device.log)
        device.log.clear()
        device.setTextResult = SetTextResult.NO_FOCUSED_FIELD
        assertTrue(executor.execute(AgentAction.TypeText("cats", true, true), mapper).isError)
        assertEquals(listOf("setText:cats:true"), device.log)
    }

    @Test
    fun `nothing acts inside a blocked app except leaving it`() = runTest {
        device.foreground = "com.example.bank"
        assertTrue(executor.execute(AgentAction.Tap(ImagePoint(1.0, 1.0)), mapper).isError)
        assertTrue(executor.execute(AgentAction.TypeText("1234", true, false), mapper).isError)
        assertTrue(executor.execute(AgentAction.PressKey(Key.ENTER), mapper).isError)
        assertTrue(executor.execute(AgentAction.PressKey(Key.NOTIFICATIONS), mapper).isError)
        assertTrue(device.log.isEmpty())
        assertFalse(executor.execute(AgentAction.PressKey(Key.HOME), mapper).isError)
        assertFalse(executor.execute(AgentAction.Wait(100), mapper).isError)
        assertEquals(listOf("global:HOME"), device.log)
    }

    @Test
    fun `open app fuzzy-matches, and refuses blocked or unknown apps`() = runTest {
        assertEquals("Opened Settings.", executor.execute(AgentAction.OpenApp("settings"), mapper).message)
        assertEquals("com.android.settings", device.foreground)
        val blocked = executor.execute(AgentAction.OpenApp("my bank"), mapper)
        assertTrue(blocked.isError)
        assertTrue("protected" in blocked.message)
        assertTrue(executor.execute(AgentAction.OpenApp("spreadsheets"), mapper).isError)
        assertEquals(listOf("open:com.android.settings"), device.log)
    }

    @Test
    fun `open app waits for a slow launch to reach the foreground`() = runTest {
        device.launchPolls = 5
        assertEquals("Opened YouTube.", executor.execute(AgentAction.OpenApp("youtube"), mapper).message)
        assertEquals("com.google.android.youtube", device.foreground)
    }

    @Test
    fun `open app accepts an app that comes up under another package`() = runTest {
        device.launchesAs = "com.google.android.apps.youtube.tv"
        assertEquals("Opened YouTube.", executor.execute(AgentAction.OpenApp("youtube"), mapper).message)
    }

    @Test
    fun `open app says so when the app never comes to the front`() = runTest {
        device.launchPolls = -1
        val outcome = executor.execute(AgentAction.OpenApp("youtube"), mapper)
        assertFalse(outcome.isError)
        assertTrue("not in front yet" in outcome.message)
        assertEquals("com.android.launcher", device.foreground)
    }

    @Test
    fun `ask user returns the answer, and no answer is an error`() = runTest {
        assertEquals("The user answered: yes", executor.execute(AgentAction.AskUser("Send?"), mapper).message)
        answer = null
        assertTrue(executor.execute(AgentAction.AskUser("Send?"), mapper).isError)
    }

    @Test
    fun `keys map to global actions`() = runTest {
        Key.entries.forEach { executor.execute(AgentAction.PressKey(it), mapper) }
        assertEquals(
            listOf("global:BACK", "global:HOME", "global:RECENTS", "global:NOTIFICATIONS", "global:QUICK_SETTINGS", "enter",
                "global:DPAD_UP", "global:DPAD_DOWN", "global:DPAD_LEFT", "global:DPAD_RIGHT", "global:DPAD_CENTER"),
            device.log,
        )
    }
}
