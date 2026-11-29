package com.sinelynx.bricktransporter.feature.map.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.sinelynx.bricktransporter.core.model.state.DevicePosePayload
import com.sinelynx.bricktransporter.feature.map.R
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
fun BoxScope.FittedMapRobotMarker(
    pose: DevicePosePayload?,
    geo: MapGeo?,
    mapImageSize: Pair<Int, Int>?,
    bitmapSize: Pair<Int, Int>?,
    markerSize: Dp = 40.dp,
    viewportScale: Float = 1f,
    viewportOffset: Offset = Offset.Zero
) {
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { viewportSize = it }
    )
    val bitmapPoint = robotPoseToBitmapPoint(pose, geo, mapImageSize, bitmapSize) ?: return
    val bmpSize = bitmapSize ?: mapImageSize ?: return
    val viewportPoint = bitmapPointToViewportPoint(
        bitmapPoint = bitmapPoint,
        viewportSize = viewportSize,
        bitmapSize = bmpSize,
        viewportScale = viewportScale,
        viewportOffset = viewportOffset,
    ) ?: return
    RobotPoseIcon(
        center = viewportPoint,
        headingDeg = pose?.headingDeg ?: 0f,
        markerSize = markerSize
    )
}

@Composable
fun BoxScope.RobotPoseIcon(
    center: Offset,
    headingDeg: Float,
    markerSize: Dp = 40.dp
) {
    val density = LocalDensity.current
    val sizePx = with(density) { markerSize.toPx() }
    Image(
        painter = painterResource(id = R.drawable.ic_robot),
        contentDescription = "机器人位置",
        modifier = Modifier
            .offset {
                IntOffset(
                    x = (center.x - sizePx / 2f).roundToInt(),
                    y = (center.y - sizePx / 2f).roundToInt()
                )
            }
            .size(markerSize)
            .graphicsLayer(rotationZ = headingDeg)
    )
}
