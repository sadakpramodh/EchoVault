package com.echovault.app.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PersistedSessionStateMachineTest {
    @Test
    fun persistsUserDrivenCaptureAndRecoveryTransitions() {
        val machine = PersistedSessionStateMachine()

        assertEquals(
            PersistedSessionState.FINALIZING,
            machine.transition(PersistedSessionEvent.PAUSE_REQUESTED),
        )
        assertEquals(
            PersistedSessionState.PAUSED,
            machine.transition(PersistedSessionEvent.PAUSE_COMPLETED),
        )
        assertEquals(
            PersistedSessionState.RECORDING,
            machine.transition(PersistedSessionEvent.RESUME_REQUESTED),
        )
        assertEquals(
            PersistedSessionState.FINALIZING,
            machine.transition(PersistedSessionEvent.STOP_REQUESTED),
        )
        assertEquals(
            PersistedSessionState.STOPPED,
            machine.transition(PersistedSessionEvent.STOP_COMPLETED),
        )
    }

    @Test
    fun marksUnfinishedCaptureAsNeedingRecovery() {
        val machine = PersistedSessionStateMachine(PersistedSessionState.RECORDING)

        assertEquals(
            PersistedSessionState.RECOVERY_NEEDED,
            machine.transition(PersistedSessionEvent.RECOVERY_DETECTED),
        )
        assertThrows(IllegalStateException::class.java) {
            machine.transition(PersistedSessionEvent.RESUME_REQUESTED)
        }
        assertEquals(PersistedSessionState.RECOVERY_NEEDED, machine.state)
    }
}
