package com.echovault.app.storage

internal enum class PersistedSessionEvent {
    PAUSE_REQUESTED,
    PAUSE_COMPLETED,
    RESUME_REQUESTED,
    STOP_REQUESTED,
    STOP_COMPLETED,
    RECOVERY_DETECTED,
}

internal class PersistedSessionStateMachine(
    initialState: PersistedSessionState = PersistedSessionState.RECORDING,
) {
    @Volatile
    var state: PersistedSessionState = initialState
        private set

    fun transition(event: PersistedSessionEvent): PersistedSessionState {
        state = when (event) {
            PersistedSessionEvent.PAUSE_REQUESTED -> onlyFrom(
                PersistedSessionState.RECORDING,
                PersistedSessionState.FINALIZING,
                event,
            )
            PersistedSessionEvent.PAUSE_COMPLETED -> onlyFrom(
                PersistedSessionState.FINALIZING,
                PersistedSessionState.PAUSED,
                event,
            )
            PersistedSessionEvent.RESUME_REQUESTED -> onlyFrom(
                PersistedSessionState.PAUSED,
                PersistedSessionState.RECORDING,
                event,
            )
            PersistedSessionEvent.STOP_REQUESTED -> when (state) {
                PersistedSessionState.RECORDING,
                PersistedSessionState.PAUSED,
                -> PersistedSessionState.FINALIZING
                else -> invalid(event)
            }
            PersistedSessionEvent.STOP_COMPLETED -> onlyFrom(
                PersistedSessionState.FINALIZING,
                PersistedSessionState.STOPPED,
                event,
            )
            PersistedSessionEvent.RECOVERY_DETECTED -> when (state) {
                PersistedSessionState.RECORDING,
                PersistedSessionState.FINALIZING,
                -> PersistedSessionState.RECOVERY_NEEDED
                else -> invalid(event)
            }
        }
        return state
    }

    private fun onlyFrom(
        expected: PersistedSessionState,
        next: PersistedSessionState,
        event: PersistedSessionEvent,
    ): PersistedSessionState {
        if (state != expected) invalid(event)
        return next
    }

    private fun invalid(event: PersistedSessionEvent): Nothing =
        error("Cannot apply $event while session is $state")
}
