package com.echovault.app.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CaptureStateMachineTest {
    @Test
    fun supportsUserDrivenStartPauseResumeAndStop() {
        val machine = CaptureStateMachine()

        assertEquals(CaptureState.STARTING, machine.transition(CaptureEvent.START_REQUESTED))
        assertEquals(CaptureState.RECORDING, machine.transition(CaptureEvent.CAPTURE_STARTED))
        assertEquals(CaptureState.PAUSING, machine.transition(CaptureEvent.PAUSE_REQUESTED))
        assertEquals(CaptureState.PAUSED, machine.transition(CaptureEvent.PAUSE_COMPLETED))
        assertEquals(CaptureState.STARTING, machine.transition(CaptureEvent.RESUME_REQUESTED))
        assertEquals(CaptureState.RECORDING, machine.transition(CaptureEvent.CAPTURE_STARTED))
        assertEquals(CaptureState.STOPPING, machine.transition(CaptureEvent.STOP_REQUESTED))
        assertEquals(CaptureState.STOPPED, machine.transition(CaptureEvent.STOP_COMPLETED))
    }

    @Test
    fun rejectsResumeWhileRecording() {
        val machine = CaptureStateMachine(CaptureState.RECORDING)

        assertThrows(IllegalStateException::class.java) {
            machine.transition(CaptureEvent.RESUME_REQUESTED)
        }
        assertEquals(CaptureState.RECORDING, machine.state)
    }

    @Test
    fun reportsCaptureFailuresAsTerminalState() {
        val machine = CaptureStateMachine(CaptureState.STARTING)

        assertEquals(CaptureState.FAILED, machine.transition(CaptureEvent.FAILED))
    }
}
