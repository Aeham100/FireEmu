package com.fireemu.core.emu

enum class EmulatorState { STOPPED, STARTING, RUNNING, PAUSED, FAILED }

enum class EmulatorEvent { START, START_SUCCEEDED, PAUSE, RESUME, RESTART, STOP, FAIL }

/**
 * Lifecycle of one emulated guest.
 *
 *     STOPPED --START--> STARTING --START_SUCCEEDED--> RUNNING
 *                          |                            |  ^
 *                          +--FAIL--> FAILED            |  | RESUME
 *                                       ^               v  |
 *     RUNNING/PAUSED --RESTART--> STARTING            PAUSED
 *     RUNNING/PAUSED/FAILED --STOP--> STOPPED
 *
 * Invalid events are rejected without changing state, so the UI can never
 * end up showing a guest as "running" when the backend refused to start.
 */
class EmulatorStateMachine(initial: EmulatorState = EmulatorState.STOPPED) {

    var state: EmulatorState = initial
        private set

    val isRunning: Boolean get() = state == EmulatorState.RUNNING || state == EmulatorState.PAUSED

    data class Transition(
        val accepted: Boolean,
        val from: EmulatorState,
        val to: EmulatorState,
        val event: EmulatorEvent,
        val message: String?
    )

    fun canHandle(event: EmulatorEvent): Boolean = transitionTarget(state, event) != null

    fun dispatch(event: EmulatorEvent): Transition {
        val from = state
        val target = transitionTarget(from, event)
        return if (target == null) {
            Transition(
                accepted = false,
                from = from,
                to = from,
                event = event,
                message = "Event $event is not valid while the emulator is ${from.name.lowercase()}."
            )
        } else {
            state = target
            Transition(accepted = true, from = from, to = target, event = event, message = null)
        }
    }

    /** Forces the machine back to STOPPED (used after a hard backend failure). */
    fun reset() {
        state = EmulatorState.STOPPED
    }

    companion object {
        fun transitionTarget(from: EmulatorState, event: EmulatorEvent): EmulatorState? = when (event) {
            EmulatorEvent.START ->
                if (from == EmulatorState.STOPPED || from == EmulatorState.FAILED) EmulatorState.STARTING else null
            EmulatorEvent.START_SUCCEEDED ->
                if (from == EmulatorState.STARTING) EmulatorState.RUNNING else null
            EmulatorEvent.PAUSE ->
                if (from == EmulatorState.RUNNING) EmulatorState.PAUSED else null
            EmulatorEvent.RESUME ->
                if (from == EmulatorState.PAUSED) EmulatorState.RUNNING else null
            EmulatorEvent.RESTART ->
                if (from == EmulatorState.RUNNING || from == EmulatorState.PAUSED) EmulatorState.STARTING else null
            EmulatorEvent.STOP ->
                if (from == EmulatorState.RUNNING || from == EmulatorState.PAUSED ||
                    from == EmulatorState.STARTING || from == EmulatorState.FAILED
                ) EmulatorState.STOPPED else null
            EmulatorEvent.FAIL ->
                if (from == EmulatorState.STARTING || from == EmulatorState.RUNNING ||
                    from == EmulatorState.PAUSED
                ) EmulatorState.FAILED else null
        }
    }
}
