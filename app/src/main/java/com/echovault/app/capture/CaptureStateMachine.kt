package com.echovault.app.capture

internal enum class CaptureState {
    IDLE,
    STARTING,
    RECORDING,
    PAUSING,
    PAUSED,
    STOPPING,
    STOPPED,
    INTERRUPTED,
    FAILED,
}

internal enum class CaptureEvent {
    START_REQUESTED,
    CAPTURE_STARTED,
    PAUSE_REQUESTED,
    PAUSE_COMPLETED,
    RESUME_REQUESTED,
    STOP_REQUESTED,
    STOP_COMPLETED,
    INTERRUPTED,
    FAILED,
}

internal class CaptureStateMachine(initialState: CaptureState = CaptureState.IDLE) {
    @Volatile
    var state: CaptureState = initialState
        private set

    fun transition(event: CaptureEvent): CaptureState {
        val next = when (event) {
            CaptureEvent.START_REQUESTED -> when (state) {
                CaptureState.IDLE, CaptureState.STOPPED, CaptureState.INTERRUPTED, CaptureState.FAILED ->
                    CaptureState.STARTING
                else -> invalid(event)
            }
            CaptureEvent.CAPTURE_STARTED -> onlyFrom(CaptureState.STARTING, CaptureState.RECORDING, event)
            CaptureEvent.PAUSE_REQUESTED -> onlyFrom(CaptureState.RECORDING, CaptureState.PAUSING, event)
            CaptureEvent.PAUSE_COMPLETED -> onlyFrom(CaptureState.PAUSING, CaptureState.PAUSED, event)
            CaptureEvent.RESUME_REQUESTED -> onlyFrom(CaptureState.PAUSED, CaptureState.STARTING, event)
            CaptureEvent.STOP_REQUESTED -> when (state) {
                CaptureState.STARTING, CaptureState.RECORDING, CaptureState.PAUSING, CaptureState.PAUSED ->
                    CaptureState.STOPPING
                else -> invalid(event)
            }
            CaptureEvent.STOP_COMPLETED -> onlyFrom(CaptureState.STOPPING, CaptureState.STOPPED, event)
            CaptureEvent.INTERRUPTED -> when (state) {
                CaptureState.STARTING, CaptureState.RECORDING, CaptureState.PAUSING,
                CaptureState.PAUSED, CaptureState.STOPPING ->
                    CaptureState.INTERRUPTED
                else -> invalid(event)
            }
            CaptureEvent.FAILED -> when (state) {
                CaptureState.STARTING, CaptureState.RECORDING, CaptureState.PAUSING,
                CaptureState.PAUSED, CaptureState.STOPPING ->
                    CaptureState.FAILED
                else -> invalid(event)
            }
        }
        state = next
        return state
    }

    private fun onlyFrom(
        expected: CaptureState,
        next: CaptureState,
        event: CaptureEvent,
    ): CaptureState {
        if (state != expected) invalid(event)
        return next
    }

    private fun invalid(event: CaptureEvent): Nothing =
        error("Cannot apply $event while capture is $state")
}
