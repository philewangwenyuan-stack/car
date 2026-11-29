package com.sinelynx.bricktransporter.feature.map.create.model

import kotlin.math.hypot

internal fun distanceBetween(first: MapWorldPoint, second: MapWorldPoint): Float =
    hypot(second.x - first.x, second.y - first.y)

/** 每隔 [step] 个点保留一个，并始终保留路线终点，避免下发路线提前结束。 */
internal fun sampleRoadCenterLine(
    points: List<MapWorldPoint>,
    step: Int = 10
): List<MapWorldPoint> {
    require(step > 0) { "step must be greater than 0" }
    if (points.size <= 2) return points
    val sampled = points.filterIndexed { index, _ -> index % step == 0 }.toMutableList()
    if (sampled.last() != points.last()) sampled += points.last()
    return sampled
}

/** 将车辆中心轨迹扩展为具有真实面积的路网走廊多边形。 */
internal fun buildRoadCoveragePolygon(
    centerLine: List<MapWorldPoint>,
    widthM: Float = DEFAULT_ROAD_WIDTH_M
): List<MapWorldPoint> {
    if (centerLine.size < 2 || widthM <= 0f) return emptyList()
    val halfWidthM = widthM / 2f

    val left = ArrayList<MapWorldPoint>(centerLine.size)
    val right = ArrayList<MapWorldPoint>(centerLine.size)
    centerLine.forEachIndexed { index, point ->
        val previous = centerLine[(index - 1).coerceAtLeast(0)]
        val next = centerLine[(index + 1).coerceAtMost(centerLine.lastIndex)]
        val dx = next.x - previous.x
        val dy = next.y - previous.y
        val length = hypot(dx, dy).coerceAtLeast(0.0001f)
        val normalX = -dy / length
        val normalY = dx / length
        left += MapWorldPoint(point.x + normalX * halfWidthM, point.y + normalY * halfWidthM)
        right += MapWorldPoint(point.x - normalX * halfWidthM, point.y - normalY * halfWidthM)
    }
    return left + right.asReversed()
}

internal fun polygonArea(points: List<MapWorldPoint>): Float {
    if (points.size < 3) return 0f
    var twiceArea = 0.0
    points.indices.forEach { index ->
        val current = points[index]
        val next = points[(index + 1) % points.size]
        twiceArea += current.x * next.y - next.x * current.y
    }
    return (kotlin.math.abs(twiceArea) / 2.0).toFloat()
}

/**
 * 使用修复画笔从擦除笔迹中移除命中的采样点，并将剩余点重新切分为连续笔迹。
 * 修复只影响已擦除数据，因此不会越过当前路网外边界新增区域。
 */
internal fun restoreEraseStrokes(
    eraseStrokes: List<CreateMapEraseStroke>,
    restorePoints: List<MapWorldPoint>,
    restoreRadiusM: Float
): List<CreateMapEraseStroke> {
    if (restorePoints.isEmpty() || restoreRadiusM <= 0f) return eraseStrokes
    return eraseStrokes.flatMap { stroke ->
        val segments = mutableListOf<MutableList<MapWorldPoint>>()
        stroke.points.forEach { point ->
            val isRestored = restorePoints.any { restorePoint ->
                distanceBetween(point, restorePoint) <= restoreRadiusM + stroke.radiusM
            }
            if (isRestored) return@forEach
            val segment = segments.lastOrNull()
            if (segment == null || segment.lastOrNull()?.let { previous ->
                    distanceBetween(previous, point) > stroke.radiusM * 3f
                } == true
            ) {
                segments += mutableListOf(point)
            } else {
                segment += point
            }
        }
        segments.filter { it.isNotEmpty() }.map { points -> stroke.copy(points = points) }
    }
}
