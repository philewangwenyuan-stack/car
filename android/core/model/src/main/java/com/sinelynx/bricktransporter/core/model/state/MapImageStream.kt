package com.sinelynx.bricktransporter.core.model.state

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class MapImagePayload(
    val imageBytes: ByteArray,
    val mapWidth: Int,
    val mapHeight: Int,
    val resolution: Float,
    val originX: Double,
    val originY: Double,
    val headingDeg: Float,
    val sourceWidth: Int = mapWidth,
    val sourceHeight: Int = mapHeight,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MapImagePayload) return false
        if (!imageBytes.contentEquals(other.imageBytes)) return false
        if (mapWidth != other.mapWidth) return false
        if (mapHeight != other.mapHeight) return false
        if (resolution != other.resolution) return false
        if (originX != other.originX) return false
        if (originY != other.originY) return false
        if (headingDeg != other.headingDeg) return false
        if (sourceWidth != other.sourceWidth) return false
        if (sourceHeight != other.sourceHeight) return false
        return true
    }

    override fun hashCode(): Int {
        var result = imageBytes.contentHashCode()
        result = 31 * result + mapWidth
        result = 31 * result + mapHeight
        result = 31 * result + resolution.hashCode()
        result = 31 * result + originX.hashCode()
        result = 31 * result + originY.hashCode()
        result = 31 * result + headingDeg.hashCode()
        result = 31 * result + sourceWidth
        result = 31 * result + sourceHeight
        return result
    }
}

object MapImageStream {
    private val _mapImageBytes = MutableStateFlow<ByteArray?>(null)
    val mapImageBytes: StateFlow<ByteArray?> = _mapImageBytes.asStateFlow()
    private val _payload = MutableStateFlow<MapImagePayload?>(null)
    val payload: StateFlow<MapImagePayload?> = _payload.asStateFlow()

    fun publish(bytes: ByteArray) {
        _mapImageBytes.value = bytes
    }

    fun publish(payload: MapImagePayload) {
        _payload.value = payload
        _mapImageBytes.value = payload.imageBytes
    }
}
