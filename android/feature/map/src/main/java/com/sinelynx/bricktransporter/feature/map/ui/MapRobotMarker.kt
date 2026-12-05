package com.sinelynx.bricktransporter.feature.map.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.sinelynx.bricktransporter.core.model.state.DevicePosePayload
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRaster
import com.sinelynx.bricktransporter.feature.map.viewmodel.MapGeo
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

fun robotPoseToBitmapPoint(
    pose: DevicePosePayload?,
    geo: MapGeo?,
    mapImageSize: Pair<Int, Int>?,
    bitmapSize: Pair<Int, Int>?
): Offset? {
    pose ?: return null
    geo ?: return null
    if (!pose.x.isFinite() || !pose.y.isFinite()) return null
    val mapSize = mapImageSize ?: (geo.mapWidth to geo.mapHeight)
    val bmpSize = bitmapSize ?: mapSize
    if (
        geo.resolution <= 0f ||
        geo.mapWidth <= 0 ||
        geo.mapHeight <= 0 ||
        mapSize.first <= 0 ||
        mapSize.second <= 0 ||
        bmpSize.first <= 0 ||
        bmpSize.second <= 0
    ) {
        return null
    }

    val rad = Math.toRadians(geo.headingDeg.toDouble())
    val c = cos(rad).toFloat()
    val s = sin(rad).toFloat()
    val dx = pose.x - geo.originX.toFloat()
    val dy = pose.y - geo.originY.toFloat()
    val localXM = c * dx + s * dy
    val localYM = -s * dx + c * dy
    val tcpX = localXM / geo.resolution
    val tcpY = geo.mapHeight - localYM / geo.resolution
    if (tcpX < 0f || tcpX > mapSize.first || tcpY < 0f || tcpY > mapSize.second) {
        return null
    }
    return Offset(
        x = tcpX * bmpSize.first / mapSize.first.toFloat(),
        y = tcpY * bmpSize.second / mapSize.second.toFloat()
    )
}

fun bitmapPointToViewportPoint(
    bitmapPoint: Offset,
    viewportSize: IntSize,
    bitmapSize: Pair<Int, Int>,
    viewportScale: Float = 1f,
    viewportOffset: Offset = Offset.Zero,
): Offset? {
    if (
        viewportSize.width <= 0 ||
        viewportSize.height <= 0 ||
        bitmapSize.first <= 0 ||
        bitmapSize.second <= 0
    ) {
        return null
    }
    val fittedScale = minOf(
        viewportSize.width / bitmapSize.first.toFloat(),
        viewportSize.height / bitmapSize.second.toFloat(),
    )
    val imageOffset = Offset(
        x = (viewportSize.width - bitmapSize.first * fittedScale) / 2f,
        y = (viewportSize.height - bitmapSize.second * fittedScale) / 2f,
    )
    return Offset(
        x = (imageOffset.x + bitmapPoint.x * fittedScale) * viewportScale + viewportOffset.x,
        y = (imageOffset.y + bitmapPoint.y * fittedScale) * viewportScale + viewportOffset.y,
    )
}

@Composable
fun FittedMapPath(
    points: List<DevicePosePayload>,
    geo: MapGeo?,
    mapImageSize: Pair<Int, Int>?,
    bitmapSize: Pair<Int, Int>?,
    color: Color,
    strokeWidth: Dp = 4.dp,
    viewportScale: Float = 1f,
    viewportOffset: Offset = Offset.Zero,
    modifier: Modifier = Modifier,
) {
    val resolvedBitmapSize = bitmapSize ?: mapImageSize
    val density = LocalDensity.current
    val strokeWidthPx = with(density) { strokeWidth.toPx() }
    Canvas(modifier = modifier) {
        val bmpSize = resolvedBitmapSize ?: return@Canvas
        val canvasSize = IntSize(size.width.roundToInt(), size.height.roundToInt())
        var activePath: Path? = null
        var activePointCount = 0

        fun flushPath() {
            val path = activePath
            if (path != null && activePointCount >= 2) {
                drawPath(
                    path = path,
                    color = color,
                    style = Stroke(
                        width = strokeWidthPx,
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    ),
                )
            }
            activePath = null
            activePointCount = 0
        }

        points.forEach { point ->
            val viewportPoint = robotPoseToBitmapPoint(
                pose = point,
                geo = geo,
                mapImageSize = mapImageSize,
                bitmapSize = bitmapSize,
            )?.let { bitmapPoint ->
                bitmapPointToViewportPoint(
                    bitmapPoint = bitmapPoint,
                    viewportSize = canvasSize,
                    bitmapSize = bmpSize,
                    viewportScale = viewportScale,
                    viewportOffset = viewportOffset,
                )
            }
            if (viewportPoint == null) {
                flushPath()
            } else {
                val path = activePath ?: Path().also {
                    it.moveTo(viewportPoint.x, viewportPoint.y)
                    activePath = it
                }
                if (activePointCount > 0) {
                    path.lineTo(viewportPoint.x, viewportPoint.y)
                }
                activePointCount += 1
            }
        }
        flushPath()
    }
}

@Composable
fun FittedMapRobotMarker(
    pose: DevicePosePayload?,
    geo: MapGeo?,
    mapImageSize: Pair<Int, Int>?,
    bitmapSize: Pair<Int, Int>?,
    viewportScale: Float = 1f,
    viewportOffset: Offset = Offset.Zero
) {
    pose ?: return
    geo ?: return
    val gridSize = mapImageSize ?: (geo.mapWidth to geo.mapHeight)
    val bmpSize = bitmapSize ?: return
    val bitmapPoint = robotPoseToBitmapPoint(pose, geo, mapImageSize, bitmapSize) ?: return
    Canvas(
        Modifier.fillMaxSize().clipToBounds().semantics { contentDescription = "车辆轮廓及朝向" },
    ) {
        val viewportSize = IntSize(size.width.roundToInt(), size.height.roundToInt())
        val center = bitmapPointToViewportPoint(
            bitmapPoint, viewportSize, bmpSize, viewportScale, viewportOffset,
        ) ?: return@Canvas
        val scale = minOf(
            viewportSize.width / bmpSize.first.toFloat(),
            viewportSize.height / bmpSize.second.toFloat(),
        ) * viewportScale
        val pixelsPerMeter = Offset(
            x = scale * bmpSize.first / gridSize.first / geo.resolution,
            y = scale * bmpSize.second / gridSize.second / geo.resolution,
        )
        val footprint = projectRobotFootprint(center, pose.headingDeg, geo.headingDeg, pixelsPerMeter)
            ?: return@Canvas
        val outline = polygonPath(footprint.outline)
        val color = Color(0xFF006EA5)
        drawPath(outline, color.copy(alpha = 0.28f))
        drawPath(outline, color, style = Stroke(1.dp.toPx(), join = StrokeJoin.Round))
        drawPath(polygonPath(footprint.arrow), color)
    }
}

@Composable
internal fun RasterMapRobotFootprint(
    pose: DevicePosePayload?,
    raster: CreateMapRaster,
    bitmapSize: Pair<Int, Int>,
    zoom: Float = 1f,
    pan: Offset = Offset.Zero,
) {
    FittedMapRobotMarker(
        pose = pose,
        geo = MapGeo(
            mapWidth = raster.rawGridWidth,
            mapHeight = raster.rawGridHeight,
            resolution = raster.geo.resolution,
            originX = raster.geo.originX,
            originY = raster.geo.originY,
            headingDeg = raster.geo.headingDeg,
        ),
        mapImageSize = null,
        bitmapSize = bitmapSize,
        viewportScale = zoom,
        viewportOffset = pan,
    )
}

// 车式导航 costmap_common_params.yaml 的轮廓。base_link 在后轴中心，+X 朝车头。
private const val FRONT_EDGE_METERS = 1.57f
private const val REAR_EDGE_METERS = -0.65f
private const val HALF_WIDTH_METERS = 0.555f

internal data class RobotFootprintProjection(val outline: List<Offset>, val arrow: List<Offset>)

internal fun projectRobotFootprint(
    center: Offset,
    headingDeg: Float,
    mapHeadingDeg: Float,
    pixelsPerMeter: Offset,
): RobotFootprintProjection? {
    val headingOnMapDeg = headingDeg - mapHeadingDeg
    if (!center.x.isFinite() || !center.y.isFinite() || !headingOnMapDeg.isFinite() ||
        !pixelsPerMeter.x.isFinite() || !pixelsPerMeter.y.isFinite() ||
        pixelsPerMeter.x <= 0f || pixelsPerMeter.y <= 0f
    ) return null
    val radians = Math.toRadians(headingOnMapDeg.toDouble())
    val c = cos(radians).toFloat()
    val s = sin(radians).toFloat()
    fun project(forward: Float, left: Float) = center + Offset(
        x = (forward * c - left * s) * pixelsPerMeter.x,
        y = -(forward * s + left * c) * pixelsPerMeter.y,
    )

    return RobotFootprintProjection(
        outline = listOf(
            project(FRONT_EDGE_METERS, HALF_WIDTH_METERS),
            project(REAR_EDGE_METERS, HALF_WIDTH_METERS),
            project(REAR_EDGE_METERS, -HALF_WIDTH_METERS),
            project(FRONT_EDGE_METERS, -HALF_WIDTH_METERS),
        ),
        arrow = listOf(
            project(1.32f, 0f),
            project(0.86f, 0.26f),
            project(0.86f, 0.09f),
            project(0f, 0.09f),
            project(0f, -0.09f),
            project(0.86f, -0.09f),
            project(0.86f, -0.26f),
        ),
    )
}

private fun polygonPath(points: List<Offset>) = Path().apply {
    moveTo(points.first().x, points.first().y)
    points.drop(1).forEach { lineTo(it.x, it.y) }
    close()
}
