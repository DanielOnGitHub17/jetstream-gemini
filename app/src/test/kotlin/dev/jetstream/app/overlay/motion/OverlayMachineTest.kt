package dev.jetstream.app.overlay.motion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OverlayMachineTest {
    private val machine = OverlayMachine(restHoldMs = 1_500L, quietAfterMs = 8_000L)

    @Test
    fun aSpokenTaskGoesListeningWorkingRestingIdle() {
        assertEquals(Mode.IDLE, machine.update(Signals(), 0L))
        assertEquals(Mode.LISTENING, machine.update(Signals(listening = true), 100L))
        assertEquals(Mode.LISTENING, machine.update(Signals(listening = true, voiced = true), 900L))
        assertEquals(Mode.WORKING, machine.update(Signals(busy = true), 2_000L))
        assertEquals(Mode.RESTING, machine.update(Signals(), 9_000L))
        assertEquals(10_500L, machine.nextCheckAt())
        assertEquals(Mode.RESTING, machine.update(Signals(), 10_499L))
        assertEquals(Mode.IDLE, machine.update(Signals(), 10_500L))
        assertNull(machine.nextCheckAt())
    }

    @Test
    fun confirmationComesFirst() {
        assertEquals(Mode.CONFIRMING, machine.update(Signals(busy = true, confirming = true, listening = true, offer = true), 0L))
        assertEquals(Mode.WORKING, machine.update(Signals(busy = true), 10L))
    }

    @Test
    fun aPausedTaskRestsAndAQuestionListens() {
        assertEquals(Mode.RESTING, machine.update(Signals(busy = true, paused = true), 0L))
        assertNull(machine.nextCheckAt())
        assertEquals(Mode.LISTENING, machine.update(Signals(busy = true, asking = true, listening = true), 10L))
        assertEquals(Mode.WORKING, machine.update(Signals(busy = true, listening = true), 20L))
    }

    @Test
    fun quietListeningRestsUntilAVoiceIsHeard() {
        assertEquals(Mode.LISTENING, machine.update(Signals(listening = true), 0L))
        assertEquals(8_000L, machine.nextCheckAt())
        assertEquals(Mode.LISTENING, machine.update(Signals(listening = true), 7_999L))
        assertEquals(Mode.RESTING, machine.update(Signals(listening = true), 8_000L))
        assertEquals(Mode.LISTENING, machine.update(Signals(listening = true, voiced = true), 12_000L))
        assertEquals(Mode.LISTENING, machine.update(Signals(listening = true), 19_999L))
        assertEquals(Mode.RESTING, machine.update(Signals(listening = true), 20_000L))
    }

    @Test
    fun listeningThatEndsWithoutATaskGoesStraightBack() {
        machine.update(Signals(listening = true), 0L)
        assertEquals(Mode.IDLE, machine.update(Signals(), 500L))
    }

    @Test
    fun anOfferShowsOnTheBarAndATaskEndsTheRest() {
        assertEquals(Mode.OFFER, machine.update(Signals(offer = true, listening = true), 0L))
        assertEquals(Mode.LISTENING, machine.update(Signals(listening = true), 10L))
        machine.update(Signals(busy = true), 20L)
        assertEquals(Mode.RESTING, machine.update(Signals(), 30L))
        assertEquals(Mode.WORKING, machine.update(Signals(busy = true), 40L))
        assertEquals(Mode.RESTING, machine.update(Signals(), 2_000L))
        assertEquals(Mode.IDLE, machine.update(Signals(), 3_500L))
    }

    @Test
    fun aTaskThatEndsWhileListeningGoesOnListening() {
        machine.update(Signals(busy = true, listening = true), 0L)
        assertEquals(Mode.LISTENING, machine.update(Signals(listening = true), 100L))
        assertEquals(8_100L, machine.nextCheckAt())
    }
}
