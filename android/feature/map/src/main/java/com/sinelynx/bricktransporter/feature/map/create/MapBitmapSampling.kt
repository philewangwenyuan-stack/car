package com.sinelynx.bricktransporter.feature.map.create

private const val MAX_DECODE_BYTES = 16L * 1024 * 1024

internal fun mapBitmapSampleSize(
    imageWidth: Int,
    imageHeight: Int,
    viewportWidth: Int,
    viewportHeight: Int,
    zoom: Float = 1f,
): Int {
    if (imageWidth <= 0 || imageHeight <= 0 || viewportWidth <= 0 || viewportHeight <= 0) return 0
    val drawScale = minOf(viewportWidth.toDouble() / imageWidth, viewportHeight.toDouble() / imageHeight) *
        zoom.coerceAtLeast(1f)
    var sample = 1
    while (sample <= maxOf(imageWidth, imageHeight) / 2 && sample * 2.0 * drawScale <= 1.0) {
        sample *= 2
    }
    // Budget the ARGB allocation even when zoom requires more pixels.
    fun sampledPixels(length: Int) = (length.toLong() + sample - 1) / sample
    while (sampledPixels(imageWidth) * sampledPixels(imageHeight) > MAX_DECODE_BYTES / 4) {
        sample *= 2
    }
    return sample
}
