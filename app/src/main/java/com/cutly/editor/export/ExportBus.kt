package com.cutly.editor.export

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * In-process export status shared between [ExportService] and the editor UI.
 */
object ExportBus {

    data class State(
        val projectId: String? = null,
        val running: Boolean = false,
        val progress: Int = 0,
        val completedPath: String? = null,
        val error: String? = null,
    ) {
        val isIdle: Boolean get() = !running && completedPath == null && error == null
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    fun start(projectId: String) {
        _state.value = State(projectId = projectId, running = true, progress = 0)
    }

    fun progress(percent: Int) {
        val current = _state.value
        if (current.running) _state.value = current.copy(progress = percent.coerceIn(0, 100))
    }

    fun completed(path: String) {
        _state.value = State(projectId = _state.value.projectId, completedPath = path)
    }

    fun failed(message: String) {
        _state.value = State(projectId = _state.value.projectId, error = message)
    }

    fun reset() {
        _state.value = State()
    }
}
