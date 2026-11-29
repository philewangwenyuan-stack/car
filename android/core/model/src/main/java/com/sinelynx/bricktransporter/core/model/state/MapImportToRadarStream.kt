package com.sinelynx.bricktransporter.core.model.state

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class MapImportToRadarPayload(
    val resultValue: Int,
    val isSuccess: Boolean,
    val message: String
)

object MapImportToRadarStream {
    private val _payload = MutableStateFlow<MapImportToRadarPayload?>(null)
    val payload: StateFlow<MapImportToRadarPayload?> = _payload.asStateFlow()

    fun publish(payload: MapImportToRadarPayload) {
        _payload.value = payload
    }

    fun reset() {
        _payload.value = null
    }
}
