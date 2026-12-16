package dev.jetstream.core

import dev.jetstream.core.agent.LocalCommands
import dev.jetstream.core.agent.LocalCommands.Command
import dev.jetstream.core.agent.LocalCommands.Target
import dev.jetstream.core.device.SystemSetting
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class InstantPhrasingsTest {
    private fun on(name: String) = listOf(
        "turn on $name", "switch on $name", "put on $name", "flip on $name", "turn $name on", "switch $name on", "put $name on",
        "flip $name on", "set $name to on", "enable $name", "activate $name", "$name on", "turn on the $name", "turn the $name on",
    )

    private fun off(name: String) = listOf(
        "turn off $name", "switch off $name", "put off $name", "flip off $name", "turn $name off", "switch $name off", "put $name off",
        "flip $name off", "set $name to off", "disable $name", "deactivate $name", "$name off", "turn off the $name", "turn the $name off",
    )

    @Test
    fun `every way of naming a switch and of saying on or off lands on that switch and that state`() {
        var covered = 0
        for (target in Target.entries) {
            for (name in target.names) {
                on(name).forEach { assertEquals(Command.Switch(target, true), LocalCommands.parse(it), it) }
                off(name).forEach { assertEquals(Command.Switch(target, false), LocalCommands.parse(it), it) }
                covered += on(name).size + off(name).size
            }
            for (name in target.opposites) {
                on(name).forEach { assertEquals(Command.Switch(target, false), LocalCommands.parse(it), it) }
                off(name).forEach { assertEquals(Command.Switch(target, true), LocalCommands.parse(it), it) }
                covered += on(name).size + off(name).size
            }
        }
        assertEquals(868, covered)
    }

    @Test
    fun `do not disturb and the flashlight take the same wordings`() {
        val names = mapOf(
            SystemSetting.DO_NOT_DISTURB to listOf("do not disturb", "dnd", "do not disturb mode", "don't disturb", "dont disturb"),
            SystemSetting.FLASHLIGHT to listOf("flashlight", "torch", "flash light", "torchlight"),
        )
        for ((setting, said) in names) for (name in said) {
            on(name).forEach { assertEquals(Command.Direct(setting, true), LocalCommands.parse(it), it) }
            off(name).forEach { assertEquals(Command.Direct(setting, false), LocalCommands.parse(it), it) }
        }
    }

    @Test
    fun `home, back and opening an app take their everyday wordings`() {
        listOf(
            "home", "go home", "go to home", "go to the home screen", "take me home", "take me to the home screen", "home screen",
            "go back home", "go back to the home screen", "back to home", "return home", "return to the home screen", "show me the home screen",
            "home page",
        ).forEach { assertEquals(Command.Home, LocalCommands.parse(it), it) }
        listOf(
            "back", "go back", "press back", "tap back", "hit back", "go back one", "back once", "go back a screen", "previous screen",
            "go to the previous screen", "the previous page",
        ).forEach { assertEquals(Command.Back, LocalCommands.parse(it), it) }
        listOf(
            "open clock", "open the clock", "open my clock app", "launch clock", "start clock", "start up the clock", "open up clock",
            "bring up the clock", "pull up clock", "fire up the clock app",
        ).forEach { assertEquals(Command.Open("clock"), LocalCommands.parse(it), it) }
    }

    @Test
    fun `politeness and being called by name change nothing`() {
        listOf("Please turn on dark mode.", "Hey JetStream, turn on dark mode", "could you turn on dark mode please", "Turn on Dark Mode now")
            .forEach { assertEquals(Command.Switch(Target.DARK_THEME, true), LocalCommands.parse(it), it) }
    }

    @Test
    fun `a sentence that says not to, asks a question or does two things is left to the model`() {
        listOf(
            "don't turn on dark mode", "do not turn off wifi", "never turn on bluetooth", "is dark mode on", "why is wifi off",
            "turn on dark mode and open the clock", "turn on something", "dark mode", "wifi", "turn it on", "the lights are on",
            "what is on", "turn on dark mode at seven", "back to the display settings", "open settings and search for bluetooth",
            "don't go back", "which apps are on",
        ).forEach { assertNull(LocalCommands.parse(it), it) }
    }
}
