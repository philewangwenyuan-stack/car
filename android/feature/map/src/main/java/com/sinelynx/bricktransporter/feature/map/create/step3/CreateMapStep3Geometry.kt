package com.sinelynx.bricktransporter.feature.map.create.step3

import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapControlRegion
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRegionShape
import com.sinelynx.bricktransporter.feature.map.create.model.MapWorldPoint
import com.sinelynx.bricktransporter.feature.map.create.model.polygonArea
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * 校验路网多边形边界是否合法。
 *
 * 合法条件：
 * 1. 多边形顶点数必须不少于 3 个。
 * 2. 闭合多边形构成的二维物理面积不得小于定义的阈值 [MIN_ROAD_AREA_M2]。
 * 3. 边界线条不存在任何交叉自交（例如不能围成 8 字形）。
 */
internal fun isValidRoadPolygon(points: List<MapWorldPoint>): Boolean =
    points.size >= 3 &&
        polygonArea(points) >= MIN_ROAD_AREA_M2 &&
        !polygonSelfIntersects(points)

/**
 * 校验是否可以在 [point] 位置放置路网边界的拖动锚点。
 *
 * @param points 当前已有的顶点列表
 * @param point 打算移动到或新添加的目标物理点
 * @param previousIndex 与当前移动锚点在左侧相邻的顶点索引
 * @param nextIndex 与当前移动锚点在右侧相邻的顶点索引
 * @param minimumDistanceM 允许的锚点最小物理距离（米），防止节点贴得过近导致手势冲突或点重叠
 */
internal fun canPlaceAnchor(
    points: List<MapWorldPoint>,
    point: MapWorldPoint,
    previousIndex: Int,
    nextIndex: Int,
    minimumDistanceM: Float
): Boolean {
    if (points.isEmpty()) return true
    return distance(point, points[previousIndex]) >= minimumDistanceM &&
        distance(point, points[nextIndex]) >= minimumDistanceM
}

/**
 * 校验设置的控制区（如禁区）是否完整地位于多边形路网内部。
 *
 * 【算法校验机制】：
 * 1. 采样控制区轮廓点 [controlRegionBoundaryPoints]。若是矩形，取4个角点和4个中点；若是圆形，均匀取64个边界采样点。
 * 2. 校验所有的采样顶点是否都在路网内部（通过光线投射法 [containsPointInclusive]）。
 * 3. 校验控制区域的所有外包线段是否都与路网边界线段没有任何实际相交（利用 [segmentsProperlyIntersect] 检测相交）。
 *    如果采样点都在多边形内且边缘线与多边形边界线不相交，则代表区域完全在路网内部。
 */
internal fun controlRegionInsideRoad(
    region: CreateMapControlRegion,
    road: List<MapWorldPoint>
): Boolean {
    if (!isValidRoadPolygon(road)) return false
    val boundary = controlRegionBoundaryPoints(region)
    if (boundary.size < 3 || boundary.any { !road.containsPointInclusive(it) }) return false
    return boundary.indices.none { regionIndex ->
        val regionStart = boundary[regionIndex]
        val regionEnd = boundary[(regionIndex + 1) % boundary.size]
        road.indices.any { roadIndex ->
            // 检测两线段是否在内侧交叉
            segmentsProperlyIntersect(
                regionStart,
                regionEnd,
                road[roadIndex],
                road[(roadIndex + 1) % road.size]
            )
        }
    }
}

/**
 * 二维平面几何：检测一个多边形顶点序列构成的闭合折线是否自相交。
 *
 * 双重嵌套循环，遍历检测每一对不相邻的边（线段），判断它们是否发生交叉 [segmentsIntersect]。
 */
internal fun polygonSelfIntersects(points: List<MapWorldPoint>): Boolean {
    if (points.size < 4) return false
    return points.indices.any { firstIndex ->
        val firstNext = (firstIndex + 1) % points.size
        points.indices.any { secondIndex ->
            val secondNext = (secondIndex + 1) % points.size
            // 排除掉共享同一个角点的两条相邻边（相邻边本来就会交于该角点，无需校验）
            val adjacent = firstIndex == secondIndex || firstNext == secondIndex || secondNext == firstIndex
            !adjacent && segmentsIntersect(
                points[firstIndex],
                points[firstNext],
                points[secondIndex],
                points[secondNext]
            )
        }
    }
}

/**
 * 二维平面几何优化版：仅校验拖动某个顶点后，是否会导致多边形边界发生交叉。
 *
 * 【优化初衷】：
 * 用户在拖曳修改某一个锚点节点时，高频反馈下如果重新对全多边形做 O(N^2) 自交校验，在点多时会卡顿。
 * 实际上，拖曳一个节点只会改变与其相连的“左侧边”和“右侧边”两条折线段的斜率和长度。
 * 因此，只需针对性检测这两条发生改变的边是否与多边形里的其他所有非相邻边相交即可。
 */
internal fun movedAnchorKeepsPolygonSimple(
    points: List<MapWorldPoint>,
    movedIndex: Int
): Boolean {
    if (points.size < 4 || movedIndex !in points.indices) return true
    val previousEdgeIndex = (movedIndex - 1 + points.size) % points.size
    // 受影响的两条边索引
    val changedEdges = intArrayOf(previousEdgeIndex, movedIndex)
    return changedEdges.none { changedEdgeIndex ->
        val changedEdgeEnd = (changedEdgeIndex + 1) % points.size
        points.indices.any { otherEdgeIndex ->
            val otherEdgeEnd = (otherEdgeIndex + 1) % points.size
            val adjacent = changedEdgeIndex == otherEdgeIndex ||
                changedEdgeEnd == otherEdgeIndex ||
                otherEdgeEnd == changedEdgeIndex
            !adjacent && segmentsIntersect(
                points[changedEdgeIndex],
                points[changedEdgeEnd],
                points[otherEdgeIndex],
                points[otherEdgeEnd]
            )
        }
    }
}

/**
 * 转换计算：将带有旋转角度的矩形控制区域逆算转换为物理世界坐标系下的 4 个闭合顶点。
 */
internal fun rotatedRectangleCorners(region: CreateMapControlRegion): List<MapWorldPoint> {
    val rectangle = region.rectangle ?: return emptyList()
    val radians = rectangle.rotationDeg * PI.toFloat() / 180f
    val cosine = cos(radians)
    val sine = sin(radians)
    val halfWidth = rectangle.widthM / 2f
    val halfHeight = rectangle.heightM / 2f
    // 逆时针变换
    return listOf(
        -halfWidth to -halfHeight,
        halfWidth to -halfHeight,
        halfWidth to halfHeight,
        -halfWidth to halfHeight
    ).map { (x, y) ->
        MapWorldPoint(
            rectangle.center.x + x * cosine - y * sine,
            rectangle.center.y + x * sine + y * cosine
        )
    }
}

/**
 * 几何碰撞检测：检测物理坐标点 [point] 是否位于特定的控制区域 [region]（矩形或圆形）内部。
 */
internal fun regionContainsPoint(region: CreateMapControlRegion, point: MapWorldPoint): Boolean =
    when (region.shape) {
        CreateMapRegionShape.RECTANGLE -> {
            val rectangle = region.rectangle ?: return false
            // 先将点旋转相反角度，转换到矩形的局部对齐坐标系（AABB），再使用边界直接判断是否包含
            val radians = -rectangle.rotationDeg * PI.toFloat() / 180f
            val dx = point.x - rectangle.center.x
            val dy = point.y - rectangle.center.y
            val localX = dx * cos(radians) - dy * sin(radians)
            val localY = dx * sin(radians) + dy * cos(radians)
            abs(localX) <= rectangle.widthM / 2f && abs(localY) <= rectangle.heightM / 2f
        }
        CreateMapRegionShape.CIRCLE -> {
            val circle = region.circle ?: return false
            // 圆形只需校验到圆心的欧氏物理距离是否小于等于半径
            distance(circle.center, point) <= circle.radiusM
        }
        CreateMapRegionShape.POLYGON -> false
    }

/**
 * 校验某一组点位是否与控制区发生包含冲突（例如建图校验禁区内是否被错放了装载/卸载点）。
 */
internal fun regionConflictsWithPoints(
    region: CreateMapControlRegion,
    points: List<MapWorldPoint>
): Boolean = points.any { point -> regionContainsPoint(region, point) }

/**
 * 校验物理定位点 [point] 是否在多边形路网 [road] 的合理范围内。
 */
internal fun pointInsideRoad(point: MapWorldPoint, road: List<MapWorldPoint>): Boolean =
    isValidRoadPolygon(road) && road.containsPointInclusive(point)

/**
 * 角度标准化：限制在 [0, 360) 范围内。
 */
internal fun normalizeRegionDegrees(value: Float): Float = ((value % 360f) + 360f) % 360f

/**
 * 采样控制区包络边缘的顶点，主要用于禁区是否在路网内的闭合相交判定。
 *
 * - 矩形：返回 4 个旋转后的顶点，加上 4 条边线的中心点，共 8 个采样点。
 * - 圆形：均匀在 2pi 范围内极坐标采样 64 个圆周点。
 */
internal fun controlRegionBoundaryPoints(region: CreateMapControlRegion): List<MapWorldPoint> {
    return when (region.shape) {
        CreateMapRegionShape.RECTANGLE -> {
            val corners = rotatedRectangleCorners(region)
            if (corners.size != 4) return emptyList()
            corners.flatMapIndexed { index, point ->
                val next = corners[(index + 1) % corners.size]
                // 采样端点和中点
                listOf(point, MapWorldPoint((point.x + next.x) / 2f, (point.y + next.y) / 2f))
            }
        }
        CreateMapRegionShape.CIRCLE -> {
            val circle = region.circle ?: return emptyList()
            List(CIRCLE_BOUNDARY_SEGMENTS) { index ->
                val radians = 2f * PI.toFloat() * index / CIRCLE_BOUNDARY_SEGMENTS
                MapWorldPoint(
                    circle.center.x + circle.radiusM * cos(radians),
                    circle.center.y + circle.radiusM * sin(radians)
                )
            }
        }
        CreateMapRegionShape.POLYGON -> emptyList()
    }
}

/**
 * 经典光线投射奇偶性算法（Ray-Casting Algorithm）：
 * 判断给定的物理点 [point] 是否包络封闭多边形 [this]（路网）内部。
 *
 * 【算法原理】：
 * 1. 首先遍历多边形所有边，若点直接落在某条折线边上，包含关系成立，直接返回 true（包含边界）。
 * 2. 从该点水平向右引出一条无穷长射线，统计与多边形所有线段交点的次数。
 * 3. 按照奇偶判定：交点个数为奇数代表在多边形内部，交点为偶数代表在外部。
 */
private fun List<MapWorldPoint>.containsPointInclusive(point: MapWorldPoint): Boolean {
    // 校验点是否直接落在某条边线上
    indices.forEach { index ->
        if (pointOnSegment(point, this[index], this[(index + 1) % size])) return true
    }
    var inside = false
    var previous = lastIndex
    indices.forEach { current ->
        val currentPoint = this[current]
        val previousPoint = this[previous]
        // 射线与线段 Y 方向发生跨越相交
        if ((currentPoint.y > point.y) != (previousPoint.y > point.y)) {
            // 计算交叉处的 X 坐标
            val crossingX = (previousPoint.x - currentPoint.x) * (point.y - currentPoint.y) /
                (previousPoint.y - currentPoint.y) + currentPoint.x
            // 射线往右引出相交
            if (point.x < crossingX) inside = !inside
        }
        previous = current
    }
    return inside
}

/**
 * 线段求交：判断线段1（firstStart-firstEnd）与线段2（secondStart-secondEnd）是否相交。
 *
 * 【算法原理】：
 * 1. 采用平面几何的排斥实验和跨立实验（Orientation 交叉方向）。
 * 2. 统计 Orientation 叉积走向走向（顺时针/逆时针）。
 * 3. 若发生共线特殊情况，通过 `pointOnSegment` 校验共线点是否在线段内部。
 */
private fun segmentsIntersect(
    firstStart: MapWorldPoint,
    firstEnd: MapWorldPoint,
    secondStart: MapWorldPoint,
    secondEnd: MapWorldPoint
): Boolean {
    val firstA = orientation(firstStart, firstEnd, secondStart)
    val firstB = orientation(firstStart, firstEnd, secondEnd)
    val secondA = orientation(secondStart, secondEnd, firstStart)
    val secondB = orientation(secondStart, secondEnd, firstEnd)
    
    // 跨立判定：走向符号相反，代表跨立线段，必定相交
    if (firstA * firstB < -GEOMETRY_EPSILON && secondA * secondB < -GEOMETRY_EPSILON) return true
    
    // 特殊情况：共线相交校验
    return (abs(firstA) <= GEOMETRY_EPSILON && pointOnSegment(secondStart, firstStart, firstEnd)) ||
        (abs(firstB) <= GEOMETRY_EPSILON && pointOnSegment(secondEnd, firstStart, firstEnd)) ||
        (abs(secondA) <= GEOMETRY_EPSILON && pointOnSegment(firstStart, secondStart, secondEnd)) ||
        (abs(secondB) <= GEOMETRY_EPSILON && pointOnSegment(firstEnd, secondStart, secondEnd))
}

/**
 * 强线段交叉求交：只检测线段在内部非顶点共线发生的交叉相交（Proper Intersection）。
 * 顶点接触不算相交，仅在内侧有真正交点时返回 true。
 */
private fun segmentsProperlyIntersect(
    firstStart: MapWorldPoint,
    firstEnd: MapWorldPoint,
    secondStart: MapWorldPoint,
    secondEnd: MapWorldPoint
): Boolean {
    val firstA = orientation(firstStart, firstEnd, secondStart)
    val firstB = orientation(firstStart, firstEnd, secondEnd)
    val secondA = orientation(secondStart, secondEnd, firstStart)
    val secondB = orientation(secondStart, secondEnd, firstEnd)
    return firstA * firstB < -GEOMETRY_EPSILON && secondA * secondB < -GEOMETRY_EPSILON
}

/**
 * 判断点 [point] 是否共线落在以 [start]-[end] 为端点的线段区域内。
 */
private fun pointOnSegment(point: MapWorldPoint, start: MapWorldPoint, end: MapWorldPoint): Boolean =
    abs(orientation(start, end, point)) <= GEOMETRY_EPSILON &&
        point.x in minOf(start.x, end.x) - GEOMETRY_EPSILON..maxOf(start.x, end.x) + GEOMETRY_EPSILON &&
        point.y in minOf(start.y, end.y) - GEOMETRY_EPSILON..maxOf(start.y, end.y) + GEOMETRY_EPSILON

/**
 * 计算三点构成的叉积（向量交叉乘积），判断走向：
 * - 结果为 0：共线
 * - 结果大于 0：逆时针旋转走向
 * - 结果小于 0：顺时针旋转走向
 */
private fun orientation(first: MapWorldPoint, second: MapWorldPoint, third: MapWorldPoint): Float =
    (second.x - first.x) * (third.y - first.y) - (second.y - first.y) * (third.x - first.x)

/**
 * 物理欧几里得距离计算。
 */
private fun distance(first: MapWorldPoint, second: MapWorldPoint): Float =
    hypot(second.x - first.x, second.y - first.y)

// 合法路网的最小实际面积（平方米），防止手抖圈出面积为 0 的异常多边形
private const val MIN_ROAD_AREA_M2 = 0.01f
// 几何算法精度微小偏差值
private const val GEOMETRY_EPSILON = 0.0001f
// 圆形边界判定采样线段数
private const val CIRCLE_BOUNDARY_SEGMENTS = 64
